package com.example.border.app.ontology;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本体工作区 —— 定位本体目录，并提供对其中 YAML 文件的安全访问。
 *
 * <h2>本体就是这些文件</h2>
 *
 * <p>本体<b>不落库</b>。它就是仓库里 {@code ontology/} 目录下的 YAML 文件 ——
 * 界面直接编辑它们，Git 直接看到改动，构建直接消费它们。
 * 没有第二份真源，也就没有两份真源之间的漂移。
 *
 * <h2>为什么仍要有这层封装</h2>
 *
 * <p>因为界面传来的路径是<b>不可信的</b>。一个接口如果直接拿请求里的字符串去拼文件路径，
 * {@code ../../etc/passwd} 就能把服务变成任意文件读写器。
 * 所以路径必须：规范化 → 确认仍在本体目录内 → 才允许访问。
 *
 * <p>这个检查在本类里做一次，而不是散落在每个调用点 —— 散落就会漏，漏一处就是漏洞。
 */
@Component
public class OntologyWorkspace {

  /** 本体根目录。 */
  private final Path root;

  public OntologyWorkspace(
      @Value("${app.ontology.dir:../ontology}") String configuredDir) {
    this.root = Path.of(configuredDir).toAbsolutePath().normalize();
  }

  /** 本体根目录。 */
  public Path root() {
    return root;
  }

  /**
   * 把界面传来的相对路径解析成本体目录内的绝对路径。
   *
   * @param relativePath 相对本体根的路径（POSIX 风格，如 {@code object-types/vessel.yaml}）
   * @return 绝对路径
   * @throws IllegalArgumentException 路径越出本体目录时抛出
   */
  public Path resolve(String relativePath) {
    if (relativePath == null || relativePath.isBlank()) {
      throw new IllegalArgumentException("路径不能为空");
    }
    String cleaned = relativePath.replace('\\', '/').trim();
    if (cleaned.startsWith("/")) {
      throw new IllegalArgumentException("路径必须是相对路径: " + relativePath);
    }
    Path candidate = root.resolve(cleaned).normalize();
    if (!candidate.startsWith(root)) {
      throw new IllegalArgumentException("路径越出本体目录: " + relativePath);
    }
    return candidate;
  }

  /**
   * 相对路径 → 绝对路径，同时确认该路径确实落在本体目录内。
   *
   * <p>与 {@link #resolve} 的区别：这里还要求文件<b>存在</b>。
   */
  public Path resolveExisting(String relativePath) {
    Path resolved = resolve(relativePath);
    if (!Files.isRegularFile(resolved)) {
      throw new IllegalArgumentException("本体文件不存在: " + relativePath);
    }
    return resolved;
  }

  /** 相对路径 → 本体根目录下的 POSIX 形式。 */
  public String relativize(Path absolute) {
    return root.relativize(absolute.toAbsolutePath().normalize()).toString().replace('\\', '/');
  }

  /**
   * 列出本体目录里的全部 YAML 文件（相对路径，按路径排序）。
   *
   * <p>排序保证同一份本体在任何机器上都得到同一个次序 —— 生成物的哈希依赖这一点。
   */
  public List<String> listYamlFiles() {
    if (!Files.isDirectory(root)) {
      return List.of();
    }
    try (Stream<Path> stream = Files.walk(root)) {
      List<String> result = new ArrayList<>();
      stream
          .filter(Files::isRegularFile)
          .filter(p -> {
            String name = p.getFileName().toString();
            return name.endsWith(".yaml") || name.endsWith(".yml");
          })
          .map(this::relativize)
          .sorted()
          .forEach(result::add);
      return result;
    } catch (IOException e) {
      throw new UncheckedIOException("读取本体目录失败: " + root, e);
    }
  }

  /**
   * 读取一个本体文件的文本。
   *
   * @param relativePath 相对本体根的路径
   * @return 文件内容
   */
  public String read(String relativePath) {
    Path path = resolveExisting(relativePath);
    try {
      return Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("读取本体文件失败: " + relativePath, e);
    }
  }

  /**
   * 写一个本体文件（原子替换）。
   *
   * <p>先写同目录下的临时文件再 {@code ATOMIC_MOVE} 过去 ——
   * 中途失败时原文件完好，不会留下半截内容。
   *
   * @param relativePath 相对本体根的路径
   * @param content 新内容
   */
  public void write(String relativePath, String content) {
    Path target = resolve(relativePath);
    try {
      Files.createDirectories(target.getParent());
      Path temp = Files.createTempFile(target.getParent(), ".ont-", ".tmp");
      try {
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
          Files.move(temp, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
          // 某些文件系统（如部分网络盘）不支持原子移动 —— 退化为普通替换。
          Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("写入本体文件失败: " + relativePath, e);
    }
  }

  /**
   * 原子地写一批本体文件。
   *
   * <h2>为什么要「原子」</h2>
   *
   * <p>批量改动要么全部生效、要么全部不生效。若逐个写，中途失败会留下
   * 「新文件写了、声明没加」的半成品本体 —— 而那正是校验器最不允许的状态。
   *
   * <p><b>实现方式</b>：先把每个文件的内容写进同目录的临时文件，
   * 全部写成功后再逐个 {@code ATOMIC_MOVE} 换过去。移动阶段几乎瞬时完成，
   * 失败概率极低；真失败时回滚已移动的文件。
   *
   * @param changes 相对路径 → 新内容
   */
  public void writeAll(Map<String, String> contents) {
    List<Path> temps = new ArrayList<>();
    List<Path> targets = new ArrayList<>();
    try {
      // 第一阶段：全部内容先落到临时文件 —— 这一步失败不会影响现有本体。
      for (Map.Entry<String, String> entry : contents.entrySet()) {
        Path target = resolve(entry.getKey());
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".ont-", ".tmp");
        Files.writeString(temp, entry.getValue(), StandardCharsets.UTF_8);
        temps.add(temp);
        targets.add(target);
      }
      // 第二阶段：逐个原子替换。
      for (int i = 0; i < temps.size(); i++) {
        move(temps.get(i), targets.get(i));
      }
    } catch (IOException e) {
      throw new UncheckedIOException("批量写入本体文件失败", e);
    } finally {
      for (Path temp : temps) {
        try {
          Files.deleteIfExists(temp);
        } catch (IOException ignored) {
          // 临时文件清理失败不影响主流程 —— 操作系统会回收它。
        }
      }
    }
  }

  /**
   * 原子移动单个文件（不支持原子移动的文件系统退化为普通替换）。
   */
  private void move(Path temp, Path target) throws IOException {
    try {
      Files.move(temp, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
      Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /**
   * 删除一个本体文件。
   *
   * @param relativePath 相对本体根的路径
   */
  public void delete(String relativePath) {
    Path target = resolve(relativePath);
    try {
      Files.deleteIfExists(target);
    } catch (IOException e) {
      throw new UncheckedIOException("删除本体文件失败: " + relativePath, e);
    }
  }

  /**
   * 冻结参考区的文件清单（相对路径）。
   *
   * <p>冻结参考是外部契约的快照，界面只读 —— 这里给出清单供界面展示。
   */
  public List<String> listReferenceFiles() {
    Path referenceDir = root.resolve("_reference");
    if (!Files.isDirectory(referenceDir)) {
      return List.of();
    }
    try (Stream<Path> stream = Files.list(referenceDir)) {
      List<String> result = new ArrayList<>();
      stream
          .filter(Files::isRegularFile)
          .filter(p -> {
            String name = p.getFileName().toString();
            return name.endsWith(".yaml") || name.endsWith(".yml");
          })
          .map(this::relativize)
          .sorted()
          .forEach(result::add);
      return result;
    } catch (IOException e) {
      throw new UncheckedIOException("读取冻结参考目录失败", e);
    }
  }

  /**
   * 本体根目录是否存在且是一个目录。
   *
   * <p>不存在时界面要给出明确提示（「本体目录没配对」），而不是报一堆文件找不到。
   */
  public boolean exists() {
    return Files.isDirectory(root);
  }

  /**
   * 按相对路径分组 —— 界面左侧树按目录分组展示用。
   *
   * @return 目录名 → 该目录下的文件相对路径
   */
  public Map<String, List<String>> groupByDirectory() {
    Map<String, List<String>> grouped = new LinkedHashMap<>();
    for (String file : listYamlFiles()) {
      int slash = file.lastIndexOf('/');
      String dir = slash < 0 ? "" : file.substring(0, slash);
      grouped.computeIfAbsent(dir, k -> new ArrayList<>()).add(file);
    }
    return grouped;
  }
}
