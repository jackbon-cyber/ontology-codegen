package com.example.border.ontology.loader;

import java.nio.file.Path;

/**
 * 本体加载异常。
 *
 * <p>消息格式固定为 {@code 文件绝对路径:行号 - 原因}，便于在构建日志中直接定位到 YAML 的具体位置。
 */
public class LoadException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String file;
  private final int line;

  public LoadException(String file, int line, String reason) {
    super(file + ":" + line + " - " + reason);
    this.file = file;
    this.line = line;
  }

  public LoadException(String file, int line, String reason, Throwable cause) {
    super(file + ":" + line + " - " + reason, cause);
    this.file = file;
    this.line = line;
  }

  /** 未知字段的固定文案：{@code 字段 <name> 不被识别}。 */
  public static LoadException unknownField(String file, int line, String fieldName) {
    return new LoadException(file, line, "字段 " + fieldName + " 不被识别");
  }

  /** 出错文件（绝对路径）。 */
  public String file() {
    return file;
  }

  /** 出错行号（1 起始；无法定位时为 0）。 */
  public int line() {
    return line;
  }
}
