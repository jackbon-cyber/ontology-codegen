package com.example.border.ontology.generator;

import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * 一次生成作业的上下文。
 *
 * @param ontology 本体快照
 * @param ontologyDir 本体目录（哈希计算与相对路径的基准）
 * @param outputRoot 输出根目录；生成物落在其 {@code generated/} 子目录下
 * @param ontologyVersion 本体版本号（{@code MAJOR.MINOR.PATCH}）
 * @param contentHash 本体内容哈希（见 {@link #computeContentHash(Path)}）
 */
public record GeneratorContext(
    Ontology ontology,
    Path ontologyDir,
    Path outputRoot,
    String ontologyVersion,
    String contentHash) {

  public GeneratorContext {
    // 一次生成作业 = 一次全新输出 —— 生成前清空生成根（保留 extension 目录）。
    //
    // <p><b>为什么必须清</b>：本体删掉一个动作后，它的生成物（执行器、事务段、
    // 副作用应用器、分支路由器）若留在输出目录里，就是一批<b>幽灵类</b>：
    // 它们仍会被 javac 编译，且可能引用已删除的对象类型 —— 构建会在与本体改动
    // 毫无关系的地方炸掉，且报错信息完全指不到真正的原因。
    //
    // <p><b>为什么保留 extension</b>：{@code extension/} 是使用者手写的代码，
    // 生成器永不触碰它（见 SpringGenerator#write 的 isUserOwned 判定）。
    clearGeneratedRoot(outputRoot);
  }

  /**
   * 清空生成根目录，但保留 {@code extension/} 目录及其内容。
   *
   * <p>这是「生成物目录里只有当前本体产物」的保证 —— 溯源契约依赖这一点：
   * 目录里的每个文件都应当能被当前本体解释。
   */
  private static void clearGeneratedRoot(Path outputRoot) {
    Path root = outputRoot.resolve("generated");
    if (!Files.isDirectory(root)) {
      return;
    }
    try (Stream<Path> stream = Files.walk(root)) {
      List<Path> victims =
          stream
              .filter(Files::isRegularFile)
              .filter(p -> !isExtensionPath(root, p))
              .toList();
      for (Path victim : victims) {
        Files.deleteIfExists(victim);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("清空生成根失败: " + root, e);
    }
  }

  /** 路径是否落在 {@code extension/} 目录下（使用者手写代码，生成器永不触碰）。 */
  private static boolean isExtensionPath(Path root, Path file) {
    Path relative = root.relativize(file);
    for (Path segment : relative) {
      if ("extension".equals(segment.toString())) {
        return true;
      }
    }
    return false;
  }

  /**
   * 计算本体内容哈希。
   *
   * <p>取本体目录下全部 {@code .yaml} / {@code .yml} 文件，<b>按相对路径排序</b>后依次拼接文件内容，
   * 再取 SHA-256 的十六进制小写表示。
   *
   * <p>排序保证同一份本体在任何机器上都得到同一个哈希；拼接「内容」而不拼接「路径」，
   * 是为了让哈希只反映本体内容本身 —— 移动文件位置不应改变哈希，但改一个字必须改变。
   */
  public static String computeContentHash(Path ontologyDir) throws IOException {
    Path root = ontologyDir.toAbsolutePath().normalize();
    List<Path> files;
    try (Stream<Path> stream = Files.walk(root)) {
      files =
          stream
              .filter(Files::isRegularFile)
              .filter(ProvenanceWriter::isYaml)
              .sorted(
                  Comparator.comparing(
                      p -> ProvenanceWriter.toPosix(root.relativize(p))))
              .toList();
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
    for (Path file : files) {
      digest.update(Files.readAllBytes(file));
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /** 生成物目录：{@code outputRoot/generated}。 */
  public Path generatedRoot() {
    return outputRoot.resolve("generated");
  }

  /** 本体描述文件的溯源路径。 */
  public String descriptorSourcePath() {
    return ProvenanceWriter.descriptorSourcePath(ontologyDir);
  }

  /** 把相对本体目录的源文件路径转成带本体目录名前缀的溯源路径。 */
  public String provenancePath(String relativeSource) {
    return ProvenanceWriter.provenancePath(ontologyDir, relativeSource);
  }
}
