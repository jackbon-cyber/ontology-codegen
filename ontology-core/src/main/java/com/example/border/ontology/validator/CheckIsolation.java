package com.example.border.ontology.validator;

import java.util.function.Consumer;

/**
 * 检查段隔离器：把某个检查段抛出的意外异常转成一条失败项，而不让它中断其余检查。
 *
 * <p><b>为什么要有隔离</b>：校验器的强要求是「一次性报告全部失败项」——
 * 单个检查段的意外崩溃不应吞掉其余检查发现的问题。崩溃本身被记为一条失败项
 * （而不是被静默吞掉），以免校验器自身的缺陷隐形。
 *
 * <p><b>捕获范围</b>：捕获 {@link Throwable} 而不只是 {@link RuntimeException}——
 * {@link Error}（{@code NoSuchMethodError}、{@code AssertionError} 等）同样是「这段检查自己坏了」，
 * 属于校验器内部的意外，与运行时异常没有区别，必须记为失败项而不是让整份报告中断。
 *
 * <p><b>例外：JVM 级错误</b>。{@link VirtualMachineError}（OOM / StackOverflow）与
 * {@link ThreadDeath} 表示 JVM 自身已不可用 —— 把它们记成一条「校验失败项」既没有意义
 * （后续检查同样会失败），也会掩盖真正的根因。这类错误<b>原样抛出</b>，让 JVM 按其既定语义处理。
 * {@link InterruptedException} 同理：先恢复线程的中断标志，再原样抛出，不把它伪装成校验失败。
 */
final class CheckIsolation {

  private CheckIsolation() {}

  /**
   * 执行一个检查段；意外抛出时把失败项交给 {@code sink}，而不向调用方抛出。
   *
   * @param section 检查段名称（作为失败项的标识）
   * @param check 检查段本体
   * @param sink 失败项的落点（通常是错误列表）
   */
  static void run(String section, Runnable check, Consumer<ValidationError> sink) {
    try {
      check.run();
    } catch (Throwable t) {
      if (isFatal(t)) {
        throwFatal(t);
      }
      sink.accept(toError(section, t));
    }
  }

  /**
   * 该异常是否为 JVM 级的致命错误（不应被记成校验失败项）。
   *
   * <p>{@link ThreadDeath} 在 Java 20 起被标记为待移除，因此这里抑制相关告警。
   */
  @SuppressWarnings({"deprecation", "removal"})
  static boolean isFatal(Throwable t) {
    return t instanceof VirtualMachineError || t instanceof ThreadDeath;
  }

  /**
   * 把一个意外异常转成失败项。
   *
   * <p>该失败项无法归属到具体源文件，因此使用已登记的哨兵值
   * {@link ValidationError#INTERNAL_FILE}；行号使用 {@link ValidationError#UNKNOWN_LINE}。
   */
  static ValidationError toError(String section, Throwable t) {
    String detail =
        t.getMessage() == null || t.getMessage().isBlank() ? "（无详细信息）" : t.getMessage();
    return new ValidationError(
        section,
        ValidationError.INTERNAL_FILE,
        ValidationError.UNKNOWN_LINE,
        "校验 "
            + section
            + " 时发生内部异常："
            + t.getClass().getSimpleName()
            + " - "
            + detail
            + "。其余检查项已照常完成",
        "这是校验器的缺陷，请把该本体与本异常一并反馈");
  }

  /**
   * 原样抛出致命异常，绝不把它伪装成校验失败项。
   *
   * <p>{@link Error} 直接原样抛出；{@link InterruptedException} 在恢复中断标志后
   * 用一个保留原始 cause 的 unchecked 包装抛出（{@link Runnable} 不能抛受检异常）。
   */
  @SuppressWarnings({"deprecation", "removal"})
  private static void throwFatal(Throwable t) {
    if (t instanceof Error error) {
      throw error;
    }
    if (t instanceof InterruptedException) {
      // 恢复中断标志 —— 吞掉中断会让上层无法感知取消请求。
      Thread.currentThread().interrupt();
      throw new IllegalStateException("校验被中断", t);
    }
    throw new IllegalStateException("校验遇到致命异常", t);
  }
}
