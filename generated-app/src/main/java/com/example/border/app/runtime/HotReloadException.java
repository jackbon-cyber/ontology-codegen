package com.example.border.app.runtime;

import com.example.border.ontology.validator.ValidationError;
import java.util.List;

/**
 * 热加载失败 —— 带足够说清楚原因的信息。
 *
 * <p><b>为什么单独一个异常类型</b>：热加载失败的<b>关键信息</b>是
 * 「旧版本还在跑，改动没生效」—— 这是使用者最需要知道的一句话。
 * 通用异常会把这句话淹没在堆栈里。
 *
 * <p><b>失败不是崩溃</b>：热加载失败<b>绝不影响</b>正在跑的动作。
 * 旧版本继续服务，改动等修好了再试。
 */
public class HotReloadException extends RuntimeException {

  private final boolean versionChanged;
  private final List<ValidationError> errors;
  private final List<String> warnings;
  private final transient Object changeReport;

  public HotReloadException(
      String message, Throwable cause, boolean versionChanged) {
    this(message, cause, versionChanged, List.of(), List.of(), null);
  }

  public HotReloadException(
      String message,
      Throwable cause,
      boolean versionChanged,
      List<ValidationError> errors,
      List<String> warnings) {
    this(message, cause, versionChanged, errors, warnings, null);
  }

  public HotReloadException(
      String message,
      Throwable cause,
      boolean versionChanged,
      List<ValidationError> errors,
      List<String> warnings,
      Object changeReport) {
    super(message, cause);
    this.versionChanged = versionChanged;
    this.errors = errors == null ? List.of() : List.copyOf(errors);
    this.warnings = warnings == null ? List.of() : List.copyOf(warnings);
    this.changeReport = changeReport;
  }

  /** 版本是否已变更（正常情况下失败即未变更）。 */
  public boolean versionChanged() {
    return versionChanged;
  }

  /** 校验错误（带行号）。 */
  public List<ValidationError> errors() {
    return errors;
  }

  /** 校验提示。 */
  public List<String> warnings() {
    return warnings;
  }

  /** 变更分析报告（若已算出）。 */
  public Object changeReport() {
    return changeReport;
  }
}
