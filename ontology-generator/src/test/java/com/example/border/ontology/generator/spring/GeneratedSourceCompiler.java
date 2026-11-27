package com.example.border.ontology.generator.spring;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * 编译期验证工具。
 *
 * <p>在测试进程里用<b>真实的 javac</b> 编译<b>真正生成的</b> {@code .java} 源码，
 * 并把 Lombok 与 MapStruct 的注解处理器挂到 {@code -processorpath} 上。
 *
 * <p>目的是把 openspec 的「单元测试生成后源码<b>可被编译器解析</b>」这条从
 * 「手工跑过一次 javac」变成<b>每次构建都自动跑的断言</b>：
 * MapStruct 上马后，若消费方没有配置注解处理器，实现类不会生成、Mapper 不会有 bean，
 * 这条验证就是唯一的守护。
 */
final class GeneratedSourceCompiler {

  /** 覆盖处理器路径的属性名 —— 供「反向验证」用（把处理器路径指向空目录应导致断言失败）。 */
  static final String PROCESSOR_PATH_PROPERTY = "generatedCompile.processorPath";

  /** 覆盖编译期 classpath 的属性名 —— 同上。 */
  static final String CLASSPATH_PROPERTY = "generatedCompile.classpath";

  /**
   * 开关 {@code -nowarn} 的属性名 —— 置为 {@code false} 时不向 javac 传 {@code -nowarn}。
   *
   * <p>用途：核实 MapStruct 的 {@code unmappedTargetPolicy = ERROR} 产生的<b>错误</b>
   * 是否独立于 {@code -nowarn} 存在（{@code -nowarn} 只压制 warning，不压制 error）。
   */
  static final String NOWARN_PROPERTY = "generatedCompile.nowarn";

  private GeneratedSourceCompiler() {}

  /** 一次编译的结果。 */
  record Result(boolean success, List<String> diagnostics, List<String> sourcePaths, Path classesDir) {

    /** 诊断中是否含 error 级消息。 */
    boolean hasErrors() {
      return diagnostics.stream().anyMatch(d -> d.startsWith("ERROR"));
    }

    /** 全部诊断拼成一段可读文本（失败时放进断言消息）。 */
    String diagnosticsText() {
      return String.join(System.lineSeparator(), diagnostics);
    }
  }

  /**
   * 编译给定的源码文件。
   *
   * @param sources 待编译的 {@code .java} 文件
   * @param classesDir class 文件输出目录
   * @throws AssertionError 当运行环境缺少 javac 时（<b>明确失败，绝不静默通过</b>）
   */
  static Result compile(List<Path> sources, Path classesDir) throws IOException {
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    requireCompiler(compiler);

    List<String> classpath = resolveClasspath();
    List<String> processorPath = resolveProcessorPath();

    Files.createDirectories(classesDir);

    DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
    List<String> options = new ArrayList<>();
    options.add("-classpath");
    options.add(String.join(java.io.File.pathSeparator, classpath));
    options.add("-processorpath");
    options.add(String.join(java.io.File.pathSeparator, processorPath));
    options.add("-d");
    options.add(classesDir.toString());
    options.add("-encoding");
    options.add("UTF-8");
    options.add("-parameters");
    options.add("-proc:full");
    if (nowarnEnabled()) {
      options.add("-nowarn");
    }

    Boolean success;
    try (StandardJavaFileManager fileManager =
        compiler.getStandardFileManager(collector, Locale.ROOT, StandardCharsets.UTF_8)) {
      Iterable<? extends JavaFileObject> units =
          fileManager.getJavaFileObjectsFromFiles(sources.stream().map(Path::toFile).toList());
      success = compiler.getTask(null, fileManager, collector, options, null, units).call();
    }

    List<String> diagnostics = new ArrayList<>();
    for (Diagnostic<? extends JavaFileObject> diagnostic : collector.getDiagnostics()) {
      diagnostics.add(format(diagnostic));
    }

    return new Result(
        Boolean.TRUE.equals(success),
        diagnostics,
        sources.stream().map(Path::toString).toList(),
        classesDir);
  }

  /**
   * 是否向 javac 传 {@code -nowarn}。
   *
   * <p>默认传；置 {@code generatedCompile.nowarn=false} 时不传 ——
   * 用于核实「未映射目标属性」被提升为 <b>error</b> 后，不再依赖 {@code -nowarn} 的压制。
   */
  private static boolean nowarnEnabled() {
    return !"false".equalsIgnoreCase(System.getProperty(NOWARN_PROPERTY, "true"));
  }

  /**
   * 要求运行环境提供 javac。
   *
   * <p>没有 javac 时<b>明确失败</b>（{@link AssertionError}）而不是「跳过」——
   * 编译期验证是本模块的硬性验收条件，静默通过等于把验收条款架空。
   */
  static void requireCompiler(JavaCompiler compiler) {
    if (compiler == null) {
      throw new AssertionError(
          "编译期验证无法执行：ToolProvider.getSystemJavaCompiler() 返回 null —— "
              + "当前运行环境是 JRE 而不是 JDK（缺少 javac）。"
              + "编译期验证是本模块的硬性验收条件，不允许被静默跳过。");
    }
  }

  /** 列出 class 输出目录下匹配给定后缀的文件（相对路径，POSIX 分隔）。 */
  static List<String> listClassFiles(Path classesDir, String suffix) throws IOException {
    if (!Files.isDirectory(classesDir)) {
      return List.of();
    }
    try (Stream<Path> stream = Files.walk(classesDir)) {
      return stream
          .filter(Files::isRegularFile)
          .map(p -> classesDir.relativize(p).toString().replace('\\', '/'))
          .filter(p -> p.endsWith(suffix))
          .sorted()
          .toList();
    }
  }

  /**
   * 为编译产物创建一个类加载器。
   *
   * <p>父加载器用当前测试的加载器 —— 这样 {@code mapstruct} / {@code spring} / {@code jakarta.persistence}
   * 这些类型能被解析，而生成物自身的类从 {@code classesDir} 加载。
   *
   * <p><b>必须复用同一个加载器</b>：生成物之间互相引用（MapperImpl → DTO → Entity），
   * 若每次 {@code load} 都新建加载器，跨加载器的类会 {@code NoClassDefFoundError}。
   */
  static ClassLoader newLoader(Path classesDir) throws IOException {
    return new URLClassLoader(
        new java.net.URL[] {classesDir.toUri().toURL()},
        GeneratedSourceCompiler.class.getClassLoader());
  }

  /** 用给定加载器加载一个类（父加载器为当前测试加载器，以便解析 mapstruct / spring 等类型）。 */
  static Class<?> load(ClassLoader loader, String className) {
    try {
      return Class.forName(className, true, loader);
    } catch (ClassNotFoundException e) {
      throw new AssertionError("编译产物中找不到类 " + className, e);
    }
  }

  // ------------------------------------------------------------------
  // classpath / processorpath 组装
  // ------------------------------------------------------------------

  /**
   * 编译期 classpath。
   *
   * <p>来源：{@code maven-dependency-plugin:build-classpath} 在 {@code generate-test-resources}
   * 阶段写出的 {@code target/test-classpath.txt}（含全部 test scope 依赖及其传递依赖）。
   * 若该文件不存在，说明构建配置出了问题 —— <b>直接失败</b>，不退化成「空 classpath 也能编译」的假象。
   *
   * <p>会剔除 {@code mapstruct-processor} 的 jar：注解处理器只应出现在 {@code -processorpath} 上，
   * 否则 javac 会从 classpath 里发现它，「去掉处理器就应当拿不到实现类」这条反向自检就失去意义。
   * {@code lombok} 的 jar 保留在 classpath 上 —— DTO 上的 {@code @Data} 注解类型需要它才能被解析。
   *
   * <p>注意：即便剔除了它，若 {@code mapstruct-processor} 出现在<b>测试进程的 classpath</b> 上，
   * javac 仍可能通过系统类加载器发现它（见 ontology-generator/pom.xml 里的说明）。
   * 因此那里刻意没有声明该依赖。
   */
  private static List<String> resolveClasspath() throws IOException {
    String override = System.getProperty(CLASSPATH_PROPERTY);
    List<String> entries;
    if (override != null && !override.isBlank()) {
      entries = splitPath(override);
    } else {
      Path file = targetDir().resolve("test-classpath.txt");
      if (!Files.isRegularFile(file)) {
        throw new AssertionError(
            "找不到编译期 classpath 文件 " + file
                + " —— maven-dependency-plugin:build-classpath 未执行，"
                + "编译期验证不能在没有 classpath 的情况下进行。");
      }
      entries = splitPath(Files.readString(file, StandardCharsets.UTF_8));
    }
    if (entries.isEmpty()) {
      throw new AssertionError("编译期 classpath 为空 —— 编译期验证会退化为空跑。");
    }
    List<String> filtered = new ArrayList<>();
    for (String entry : entries) {
      String name = Path.of(entry).getFileName().toString();
      if (name.startsWith("mapstruct-processor")) {
        continue;
      }
      filtered.add(entry);
    }
    return filtered;
  }

  /**
   * 注解处理器路径（{@code -processorpath}）。
   *
   * <p>来源：{@code maven-dependency-plugin:copy} 复制到 {@code target/processorpath} 的
   * {@code lombok} 与 {@code mapstruct-processor} 两个 jar。
   *
   * <p>若目录里没有任何 jar，则<b>默认路径下直接失败</b>（构建配置坏了）；
   * 但当路径是被测试显式覆盖（反向自检用）时，允许它指向一个空目录 ——
   * 那正是「刻意不给处理器」的场景。
   */
  private static List<String> resolveProcessorPath() throws IOException {
    String override = System.getProperty(PROCESSOR_PATH_PROPERTY);
    boolean overridden = override != null && !override.isBlank();
    Path dir = overridden ? Path.of(override) : targetDir().resolve("processorpath");
    if (!Files.isDirectory(dir)) {
      throw new AssertionError(
          "找不到注解处理器目录 " + dir + " —— lombok / mapstruct-processor 未复制到位，编译期验证无法进行。");
    }
    List<String> jars = new ArrayList<>();
    try (Stream<Path> stream = Files.list(dir)) {
      stream
          .filter(Files::isRegularFile)
          .filter(p -> p.getFileName().toString().endsWith(".jar"))
          .map(Path::toString)
          .sorted()
          .forEach(jars::add);
    }
    if (jars.isEmpty()) {
      if (!overridden) {
        throw new AssertionError(
            "注解处理器目录 " + dir + " 里没有任何 jar —— 编译期验证会退化为空跑。");
      }
      // 显式覆盖的空目录 —— 交给 javac 去搜，搜不到就是「没有处理器」。
      jars.add(dir.toString());
    }
    return jars;
  }

  /** 模块的 {@code target} 目录 —— 由测试类的 class 文件位置推导。 */
  private static Path targetDir() {
    Path location;
    try {
      location =
          Path.of(
                  GeneratedSourceCompiler.class
                      .getProtectionDomain()
                      .getCodeSource()
                      .getLocation()
                      .toURI())
              .toAbsolutePath()
              .normalize();
    } catch (Exception e) {
      throw new IllegalStateException("无法定位测试 class 文件所在目录", e);
    }
    // .../target/test-classes -> .../target
    return location.getParent();
  }

  private static List<String> splitPath(String text) {
    List<String> entries = new ArrayList<>();
    for (String part : text.split(java.io.File.pathSeparator)) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty()) {
        entries.add(trimmed);
      }
    }
    return entries;
  }

  private static String format(Diagnostic<? extends JavaFileObject> diagnostic) {
    StringBuilder sb = new StringBuilder(diagnostic.getKind().name()).append(": ");
    JavaFileObject source = diagnostic.getSource();
    if (source != null) {
      sb.append(source.getName());
      if (diagnostic.getLineNumber() > 0) {
        sb.append(':').append(diagnostic.getLineNumber());
      }
      sb.append(' ');
    }
    sb.append(diagnostic.getMessage(Locale.ROOT));
    return sb.toString();
  }
}
