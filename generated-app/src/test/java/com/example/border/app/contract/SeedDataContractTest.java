package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约测试 8：种子数据覆盖 Batch 3 验收场景所需的记录量。
 *
 * <p><b>为什么单独守种子</b>：种子是「一键跑通」的第一道门槛 ——
 * 启动后库里没数据，界面上就是空的，演示走不下去。
 * 而种子的记录量很容易在改本体时<b>不知不觉地缩水</b>：
 * 删掉一条种子 YAML 不会让任何编译或启动失败，只会让演示少一段。
 *
 * <p><b>判据来自设计文档 §7 Batch 3</b>：2 布控 / 2 船 / 3 查验任务
 * （1 待办 / 1 办理中 / 1 已结误报）/ 1 处置任务。
 */
class SeedDataContractTest {

  /** 本体目录 —— 与生成插件同源。 */
  private static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();

  /** 种子文件（相对本体根）。 */
  private static final Path SEED_FILE = Path.of("seed", "seed.yaml");

  @Test
  @DisplayName("种子数据的记录量达到 Batch 3 验收要求 —— 演示链路走得完")
  void seedMeetsBatch3Quota() throws IOException {
    String seed = readSeed();

    assertThat(countRecords(seed, "otp_control_order"))
        .as("布控指令应至少 2 条（两条链路各一条）")
        .isGreaterThanOrEqualTo(2);
    assertThat(countRecords(seed, "otp_vessel"))
        .as("船舶应至少 2 条")
        .isGreaterThanOrEqualTo(2);
    assertThat(countRecords(seed, "otp_inspection_task"))
        .as("查验任务应至少 3 条")
        .isGreaterThanOrEqualTo(3);
    assertThat(countRecords(seed, "otp_disposal_task"))
        .as("处置任务应至少 1 条")
        .isGreaterThanOrEqualTo(1);
    assertThat(countRecords(seed, "otp_person"))
        .as("人员应至少 3 条（核查员 / 指挥员 / 指挥员）")
        .isGreaterThanOrEqualTo(3);
  }

  @Test
  @DisplayName("三条查验任务各处于一个不同状态 —— 待办 / 办理中 / 已结")
  void inspectionTasksCoverThreeStatuses() throws IOException {
    String seed = readSeed();

    // 按状态统计查验任务的条数 —— 演示需要三种状态各至少一条。
    assertThat(countWithStatus(seed, "otp_inspection_task", "PENDING"))
        .as("应有至少一条待办任务（PENDING）")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithStatus(seed, "otp_inspection_task", "IN_PROGRESS"))
        .as("应有至少一条办理中任务（IN_PROGRESS）")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithStatus(seed, "otp_inspection_task", "DONE"))
        .as("应有至少一条已结任务（DONE）")
        .isGreaterThanOrEqualTo(1);
  }

  @Test
  @DisplayName("已结的那条查验任务是误报（MISS）—— 演示里有可对照的结案样本")
  void closedTaskIsAFalsePositive() throws IOException {
    String seed = readSeed();

    assertThat(countWithFieldValue(seed, "otp_inspection_task", "verification_result", "MISS"))
        .as("应至少有一条结论为 MISS 的已结任务")
        .isGreaterThanOrEqualTo(1);
  }

  @Test
  @DisplayName("种子里标了关系标注 —— 关系没建起来的，遍历接口只会静默返回空列表")
  void seedDeclaresRelationAnnotations() throws IOException {
    String seed = readSeed();

    // <b>为什么守这条</b>：外键列没被种子填充时，它恒为 null ——
    // 外键约束对 null 不生效，所以数据库层面<b>完全正常</b>，
    // 编译也过、启动也过、迁移也对。
    // 但「沿关系遍历」会返回空列表，智能体会以为「这条指令没有派生任务」。
    // 那是个<b>静默的</b>事实错误 —— 只有在种子里把关系标出来才能避免。
    //
    // 标注的键名 = 关系 id 转 snake（at_berth / matches_vessel / generates_task）。
    assertThat(countWithFieldValue(seed, "otp_vessel", "at_berth", "T01"))
        .as("船舶应标注停泊关系")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithFieldValue(seed, "otp_control_order", "belongs_to_ward", "W001"))
        .as("布控指令应标注辖区关系")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithFieldValue(seed, "otp_control_order", "matches_vessel", "413567890"))
        .as("布控指令应标注命中船舶关系")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithFieldValue(seed, "otp_inspection_task", "assigned_to", "P001"))
        .as("查验任务应标注指派关系")
        .isGreaterThanOrEqualTo(1);
    assertThat(countWithFieldValue(seed, "otp_control_order", "generates_task", "TASK-2026-001"))
        .as("布控指令应标注派生任务关系 —— one_to_many 的外键在 source 侧")
        .isGreaterThanOrEqualTo(1);
  }

  /** 读种子文件。 */
  private String readSeed() throws IOException {
    Path file = ONTOLOGY_DIR.resolve(SEED_FILE);
    assertThat(Files.isRegularFile(file)).as("种子文件应存在于 %s", file).isTrue();
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  /**
   * 统计某个对象类型的记录条数。
   *
   * <p><b>解析方式</b>：按缩进切出对象类型的小节，再数其中 {@code "- {"} 开头的行。
   * 种子 YAML 的结构是固定的（{@code objects:} 下按对象类型分组，组内每条记录以
   * {@code "- {"} 开头），这个解析足够可靠 —— 用 YAML 库反而要把本体的
   * 加载逻辑再引入一遍。
   */
  private int countRecords(String seed, String objectType) {
    List<String> lines = sectionOf(seed, objectType);
    int count = 0;
    for (String line : lines) {
      if (line.trim().startsWith("- {")) {
        count++;
      }
    }
    return count;
  }

  /** 统计某个对象类型里带有指定状态值的记录条数。 */
  private int countWithStatus(String seed, String objectType, String status) {
    return countWithFieldValue(seed, objectType, "status", status);
  }

  /**
   * 统计某个对象类型里某字段取指定值的记录条数。
   *
   * <p><b>引号可选</b>：YAML 里数值型字段常被加引号（{@code vessel_id: "413567890"}），
   * 而字符串型字段通常不加（{@code status: ACTIVE}）——
   * 两种写法都要能匹配上，否则这条断言会把「写法差异」误判成「关系没标」。
   */
  private int countWithFieldValue(String seed, String objectType, String field, String value) {
    Pattern pattern =
        Pattern.compile(
            "\\b"
                + Pattern.quote(field)
                + ":\\s*\"?"
                + Pattern.quote(value)
                + "\"?\\b");
    int count = 0;
    for (String line : sectionOf(seed, objectType)) {
      Matcher matcher = pattern.matcher(line);
      if (matcher.find()) {
        count++;
      }
    }
    return count;
  }

  /**
   * 取出某个对象类型的小节的全部行。
   *
   * <p>小节的边界由缩进决定：对象类型的键（如 {@code "  otp_control_order:"}）
   * 之后的行，直到下一个同缩进的键为止。
   */
  private List<String> sectionOf(String seed, String objectType) {
    List<String> lines = new ArrayList<>(List.of(seed.split("\n", -1)));
    int start = -1;
    int indent = 0;
    for (int index = 0; index < lines.size(); index++) {
      String line = lines.get(index);
      String trimmed = line.trim();
      if (trimmed.startsWith(objectType + ":")) {
        start = index + 1;
        indent = indentOf(line);
        break;
      }
    }
    if (start < 0) {
      return List.of();
    }
    List<String> section = new ArrayList<>();
    for (int index = start; index < lines.size(); index++) {
      String line = lines.get(index);
      if (line.trim().isEmpty()) {
        section.add(line);
        continue;
      }
      if (indentOf(line) <= indent && !line.trim().startsWith("- ")) {
        // 同级或更浅的键 —— 小节结束。
        break;
      }
      section.add(line);
    }
    return section;
  }

  /** 行的缩进宽度。 */
  private int indentOf(String line) {
    int count = 0;
    for (char c : line.toCharArray()) {
      if (c == ' ') {
        count++;
      } else {
        break;
      }
    }
    return count;
  }
}
