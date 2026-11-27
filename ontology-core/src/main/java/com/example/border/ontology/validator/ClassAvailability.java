package com.example.border.ontology.validator;

import java.util.ArrayList;
import java.util.List;

/**
 * Java 类的可用性探测。
 *
 * <p><b>为什么要区分三种结果</b>：{@code Class.forName} 的失败有两种<b>性质完全不同</b>的原因：
 *
 * <ul>
 *   <li>{@link ClassNotFoundException} —— 类<b>确实不存在</b>。若被判定的是本体里的
 *       {@code implementation.ref}，那说明本体写错了类名 ⇒ <b>本体错误</b>，必须报错。
 *   <li>{@link LinkageError}（{@link NoClassDefFoundError} / {@link ExceptionInInitializerError} /
 *       {@link UnsupportedClassVersionError} 等）—— 类<b>在 classpath 上</b>，但链接期失败
 *       （缺依赖 / 版本不符）。这是<b>环境或构建问题</b>，不是本体写错了类名 ⇒ 只能提示，不能报错。
 * </ul>
 *
 * <p>把两者合并成「不可加载」会导致「环境缺依赖」被报告成「你写错了类名」——
 * 把人引向完全错误的方向。
 *
 * <p><b>多加载器</b>：依次尝试给定的类加载器，任一能加载即为可用；
 * 若所有加载器都报 {@link ClassNotFoundException} 才是「确实不存在」；
 * 只要<b>任何一个</b>加载器报 {@link LinkageError}，就判为链接失败（更保守的判定：
 * 类存在但不可用）。
 */
final class ClassAvailability {

  /** 探测结果。 */
  enum Status {
    /** 类可加载。 */
    LOADABLE,
    /** 类确实不存在。 */
    NOT_FOUND,
    /** 类在 classpath 上但链接失败（缺依赖 / 版本不符）。 */
    LINKAGE_FAILED
  }

  private ClassAvailability() {}

  /**
   * 探测类是否可用。
   *
   * @param ref 类的全限定名
   * @param loaders 候选类加载器；为空时使用当前线程的上下文类加载器
   * @return 探测结果
   */
  static Status probe(String ref, ClassLoader... loaders) {
    List<ClassLoader> candidates = new ArrayList<>();
    for (ClassLoader loader : loaders) {
      if (loader != null) {
        candidates.add(loader);
      }
    }
    if (candidates.isEmpty()) {
      ClassLoader context = Thread.currentThread().getContextClassLoader();
      if (context != null) {
        candidates.add(context);
      }
    }
    if (candidates.isEmpty()) {
      return Status.NOT_FOUND;
    }

    Status worst = Status.NOT_FOUND;
    for (ClassLoader loader : candidates) {
      try {
        Class.forName(ref, false, loader);
        return Status.LOADABLE;
      } catch (ClassNotFoundException e) {
        // 该加载器上没有这个类 —— 继续尝试下一个加载器。
      } catch (LinkageError e) {
        // 类在 classpath 上但链接期失败（缺依赖 / 版本不符）—— 环境问题，不是本体写错类名。
        worst = Status.LINKAGE_FAILED;
      }
    }
    return worst;
  }
}
