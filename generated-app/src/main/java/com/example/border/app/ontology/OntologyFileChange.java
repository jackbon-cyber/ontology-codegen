package com.example.border.app.ontology;

/**
 * 一次本体文件改动。
 *
 * <h2>为什么需要「批量」这个概念</h2>
 *
 * <p>新增一个本体要素从来不是「加一个文件」这么单纯 ——
 * 至少要同时改三处：
 * <ol>
 *   <li>新建要素文件（如 {@code action-types/xxx.yaml}）</li>
 *   <li>在 {@code ontology.yaml} 里声明它</li>
 *   <li>在 {@code roles.yaml} 里给它对应的执行权</li>
 * </ol>
 *
 * <p>而本体的校验规则要求这三处<b>同时成立</b>：
 * 文件在但没声明 → 「未被声明的文件，它永远不会被加载」；
 * 声明了但文件不在 → 「ontology.yaml 引用的文件不存在」；
 * 动作的 {@code allow} 与角色的 {@code execute:} 不对齐 → 「缺少执行权」。
 *
 * <p>所以如果一次只能改一个文件，就会陷入<b>鸡生蛋死锁</b>：
 * 每一处单独保存都因为「另外两处还没改」而校验失败 —— 于是永远改不动。
 *
 * <p>把改动<b>打包成一批</b>、整体校验、整体落盘，是打破死锁的唯一办法。
 *
 * @param path 相对本体根的路径（POSIX 风格）
 * @param content 新内容 —— {@code DELETE} 操作时忽略
 * @param operation 操作类型
 */
public record OntologyFileChange(String path, String content, Operation operation) {

  /**
   * 文件操作类型。
   *
   * <p>用枚举而不是魔法字符串 —— 字符串写错不会编译报错，运行起来才炸。
   */
  public enum Operation {
    /** 新建文件（文件已存在则报错，避免误覆盖）。 */
    CREATE,
    /** 更新已有文件。 */
    UPDATE,
    /** 删除文件。 */
    DELETE
  }

  /**
   * 把宽松的输入规整成严格的操作类型。
   *
   * <p>前端可能传 {@code "create"} / {@code "CREATE"} / {@code null}，
   * 这里统一处理；认不出来就默认 {@link Operation#UPDATE}
   * —— 存不存在由后端校验决定，不靠前端保证。
   *
   * @param raw 原始字符串
   * @return 规整后的操作类型
   */
  public static Operation parseOperation(String raw) {
    if (raw == null) {
      return Operation.UPDATE;
    }
    return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
      case "CREATE", "NEW", "ADD" -> Operation.CREATE;
      case "DELETE", "REMOVE" -> Operation.DELETE;
      default -> Operation.UPDATE;
    };
  }

  /**
   * 规整后的操作类型。
   *
   * @return 操作类型
   */
  public Operation operationOrDefault() {
    return operation == null ? Operation.UPDATE : operation;
  }
}
