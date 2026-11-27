package com.example.border.ontology.generator.seed;

import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 关系标注 → 外键值的解析器。
 *
 * <p>外键的被引用列恒为<b>目标表的主键 {@code id}</b>（见
 * {@link com.example.border.ontology.generator.relation.ForeignKeySpec}）。
 * 但种子是人写的 —— 人不该抄 ULID，所以种子里的关系标注用的是<b>业务身份键</b>：
 *
 * <pre>
 * otp_vessel:
 *   - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}
 * </pre>
 *
 * <p>本类把 {@code at_berth: T01} 解析成「{@code otp_terminal} 中 {@code terminal_code}
 * 为 {@code T01} 的那条记录的物理主键 {@code id}」。
 *
 * <h2>匹配规则</h2>
 *
 * <ul>
 *   <li>目标对象有<b>恰好一个</b> {@code identityKeys} ⇒ 标量标注按该键匹配；
 *   <li>目标对象有<b>多个</b> {@code identityKeys} ⇒ <b>映射</b>标注按全部键的组合匹配
 *       （映射必须带上全部身份键，缺一个即报错）；
 *   <li>目标对象<b>没有</b> {@code identityKeys} ⇒ 无法按业务键匹配 ⇒ 报错；
 *   <li>匹配不到 ⇒ 报错（SHALL NOT 静默写入悬空外键值）；
 *   <li>匹配到多条 ⇒ 报错（关系标注有歧义，SHALL NOT 静默取第一条）；
 *   <li>目标对象类型在种子中<b>完全没有记录</b> ⇒ 报错。
 * </ul>
 */
final class RelationAnnotationResolver {

  private final Ontology ontology;
  private final SeedDocument document;
  private final Path seedFile;

  RelationAnnotationResolver(Ontology ontology, SeedDocument document, Path seedFile) {
    this.ontology = ontology;
    this.document = document;
    this.seedFile = seedFile;
  }

  /**
   * 解析一条关系标注，返回目标记录的物理主键 {@code id}。
   *
   * @param annotationKey 关系标注的键（如 {@code at_berth}）
   * @param targetObjectType 目标对象类型 id（如 {@code otp_terminal}）
   * @param annotationValue 标注值（标量或映射）
   */
  String resolve(String annotationKey, String targetObjectType, Object annotationValue) {
    ObjectTypeDef target = ontology.objectTypes().get(targetObjectType);
    if (target == null) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "目标对象类型未在本体中声明 —— 无法解析该关系标注");
    }

    List<String> identityKeys = target.identityKeys();
    if (identityKeys.isEmpty()) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "目标对象类型没有可用的身份键（identityKeys 为空）—— 无法按业务键解析该关系标注");
    }

    List<Map<String, Object>> targetRecords = document.recordsFor(targetObjectType);
    if (targetRecords.isEmpty()) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "目标对象类型在种子中没有记录 —— 无法解析该关系标注");
    }

    List<Map<String, Object>> matches =
        identityKeys.size() == 1
            ? matchBySingleKey(identityKeys.get(0), targetRecords, annotationKey, annotationValue,
                targetObjectType)
            : matchByKeyCombination(
                identityKeys, targetRecords, annotationKey, annotationValue, targetObjectType);

    if (matches.isEmpty()) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "在目标对象类型的记录里匹配不到该标注值");
    }
    if (matches.size() > 1) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "该标注值匹配到多条目标记录（共 " + matches.size() + " 条）—— 关系标注有歧义");
    }

    Object id = matches.get(0).get("id");
    if (id == null || String.valueOf(id).isEmpty()) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "匹配到的目标记录缺少主键 id");
    }
    return String.valueOf(id);
  }

  // ------------------------------------------------------------------
  // 两种匹配形态
  // ------------------------------------------------------------------

  /** 单身份键：标量标注值按该键匹配。 */
  private List<Map<String, Object>> matchBySingleKey(
      String identityKey,
      List<Map<String, Object>> targetRecords,
      String annotationKey,
      Object annotationValue,
      String targetObjectType) {
    if (annotationValue instanceof Map<?, ?>) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "目标对象类型只有一个身份键（" + identityKey + "）—— 标注值必须是标量，不能是映射");
    }
    String expected = scalarText(annotationValue);
    if (expected == null) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "标注值为空 —— 无法按身份键 " + identityKey + " 匹配");
    }
    List<Map<String, Object>> matches = new ArrayList<>();
    for (Map<String, Object> record : targetRecords) {
      String actual = scalarText(record.get(identityKey));
      if (expected.equals(actual)) {
        matches.add(record);
      }
    }
    return matches;
  }

  /** 多身份键：映射标注值按全部身份键的组合匹配。 */
  private List<Map<String, Object>> matchByKeyCombination(
      List<String> identityKeys,
      List<Map<String, Object>> targetRecords,
      String annotationKey,
      Object annotationValue,
      String targetObjectType) {
    if (!(annotationValue instanceof Map<?, ?> raw)) {
      throw error(
          annotationKey,
          annotationValue,
          targetObjectType,
          "目标对象类型有多个身份键（" + String.join(", ", identityKeys) + "）"
              + " —— 标注值必须是映射，且同时带上全部身份键");
    }
    Map<String, String> expected = new LinkedHashMap<>();
    for (String identityKey : identityKeys) {
      Object value = raw.get(identityKey);
      String text = scalarText(value);
      if (text == null) {
        throw error(
            annotationKey,
            annotationValue,
            targetObjectType,
            "标注值缺少身份键 " + identityKey + " —— 多身份键必须同时给出全部键值");
      }
      expected.put(identityKey, text);
    }

    List<Map<String, Object>> matches = new ArrayList<>();
    for (Map<String, Object> record : targetRecords) {
      boolean all = true;
      for (Map.Entry<String, String> entry : expected.entrySet()) {
        if (!entry.getValue().equals(scalarText(record.get(entry.getKey())))) {
          all = false;
          break;
        }
      }
      if (all) {
        matches.add(record);
      }
    }
    return matches;
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 标量值 → 文本；映射/列表等非标量返回 {@code null}。 */
  private static String scalarText(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof Map<?, ?> || value instanceof List<?>) {
      return null;
    }
    String text = String.valueOf(value);
    return text.isEmpty() ? null : text;
  }

  /** 统一形态的解析失败异常。 */
  private LoadException error(
      String annotationKey, Object annotationValue, String targetObjectType, String reason) {
    return new LoadException(
        seedFile.toAbsolutePath().normalize().toString(),
        0,
        "关系标注 "
            + annotationKey
            + ": "
            + describe(annotationValue)
            + " 解析失败（目标对象类型 "
            + targetObjectType
            + "）—— "
            + reason);
  }

  /** 标注值的可读描述（映射逐键列出，便于定位是哪个键不匹配）。 */
  private static String describe(Object value) {
    if (value instanceof Map<?, ?> map) {
      StringBuilder sb = new StringBuilder("{");
      boolean first = true;
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (!first) {
          sb.append(", ");
        }
        sb.append(entry.getKey()).append('=').append(entry.getValue());
        first = false;
      }
      return sb.append('}').toString();
    }
    return String.valueOf(value);
  }
}
