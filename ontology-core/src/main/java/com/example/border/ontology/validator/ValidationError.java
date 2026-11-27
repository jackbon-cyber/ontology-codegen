package com.example.border.ontology.validator;

/**
 * 一条校验失败记录。
 *
 * <p>字段含义：
 *
 * <ul>
 *   <li>{@code itemId} —— 失败项的标识（Object Type / Link / Action / Function / Role 的 id）。
 *   <li>{@code file} —— 失败项所在源文件的路径，<b>相对本体根目录的 POSIX 路径</b>（如 {@code
 *       action-types/actions.yaml}），与各 {@code *Def.sourceFile()} 的约定一致。
 *       <b>无法归属到具体文件的失败项</b>（例如校验器内部异常）使用已登记的哨兵值
 *       {@link #INTERNAL_FILE} —— 下游按 {@code file} 分组时须先识别该哨兵，不能把它当成路径。
 *   <li>{@code line} —— 失败项所在行号（1 起始）。<b>无法定位到具体行时为 0</b>，此时 {@code reason}
 *       中会显式说明「无法定位到具体行」——绝不用一个看起来精确的数字冒充定位结果。
 *   <li>{@code reason} —— 失败原因。
 *   <li>{@code suggestion} —— 修复建议。
 * </ul>
 *
 * @param itemId 失败项的标识
 * @param file 源文件相对路径（POSIX）；无法归属到具体文件时为 {@link #INTERNAL_FILE}
 * @param line 行号（1 起始；无法定位时为 0）
 * @param reason 失败原因
 * @param suggestion 修复建议
 */
public record ValidationError(String itemId, String file, int line, String reason, String suggestion) {

  /** 行号哨兵值：无法定位到具体行。 */
  public static final int UNKNOWN_LINE = 0;

  /**
   * 文件哨兵值：失败项<b>无法归属到具体源文件</b>（例如校验器内部异常）。
   *
   * <p>这不是一个路径 —— 它是「此处本该是路径，但没有」的显式登记值。
   * 下游按 {@code file} 分组时必须先识别本哨兵，不得把它当作相对路径处理。
   */
  public static final String INTERNAL_FILE = "（校验器内部）";

  /** 本条错误是否带可用的行号。 */
  public boolean hasLine() {
    return line > 0;
  }

  /** 一行式摘要，便于在构建日志中直接打印。 */
  public String describe() {
    return file + ":" + lineLabel() + " - [" + itemId + "] " + reason + "（建议：" + suggestion + "）";
  }

  /**
   * 行号的展示形式。
   *
   * <p>行号未知时输出「（行号未知）」而不是 {@code 0} —— {@code file:0} 看起来像一个真实行号，
   * 容易被误读成「文件第 0 行」。
   */
  private String lineLabel() {
    return hasLine() ? String.valueOf(line) : "（行号未知）";
  }
}
