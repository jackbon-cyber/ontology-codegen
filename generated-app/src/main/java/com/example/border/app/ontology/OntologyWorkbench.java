package com.example.border.app.ontology;

import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.validator.ReferenceConsistencyValidator;
import com.example.border.ontology.validator.ValidationError;
import com.example.border.ontology.validator.ValidationResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 本体工作台 —— 加载、校验、生成。
 *
 * <h2>为什么复用既有校验器</h2>
 *
 * <p>{@code OntologyLoader}（严格加载，未知字段报错带行号）与两个校验器
 * <b>已经写好，已经通过 197 个测试</b>。本类<b>一行校验逻辑都不重写</b> ——
 * 自己写一套「轻量校验」是这类系统最经典的分裂源：
 * 两套规则必然漂移，而漂移的方向通常是「界面说没问题、构建说有问题」。
 */
@Service
public class OntologyWorkbench {

  private static final Logger LOG = LoggerFactory.getLogger(OntologyWorkbench.class);

  private final OntologyWorkspace workspace;

  public OntologyWorkbench(OntologyWorkspace workspace) {
    this.workspace = workspace;
  }

  /** 本体根目录 —— 生成器要拿它算哈希与溯源路径。 */
  public java.nio.file.Path workspaceRoot() {
    return workspace.root();
  }

  /**
   * 加载本体。
   *
   * @return 本体快照
   * @throws OntologyLoadException 加载失败时抛出（携带人话原因）
   */
  public Ontology load() {
    if (!workspace.exists()) {
      throw new OntologyLoadException(
          "本体目录不存在: " + workspace.root() + "（配置项 app.ontology.dir）");
    }
    try {
      return new OntologyLoader().load(workspace.root());
    } catch (RuntimeException e) {
      throw new OntologyLoadException(describeLoadFailure(e), e);
    }
  }

  /**
   * 校验本体。
   *
   * <p>跑两个校验器并合并结果 —— 与构建期的 {@code OntologyGenerateMojo} 行为一致，
   * 保证「界面说通过」与「构建说通过」是同一件事。
   *
   * @return 合并后的校验结果（错误 + 提示）
   */
  public ValidationResult validate() {
    Ontology ontology = load();
    List<ValidationError> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    ValidationResult internal = null;
    ValidationResult consistency = null;
    try {
      internal = new com.example.border.ontology.validator.OntologyValidator()
          .validate(ontology, workspace.root());
    } catch (RuntimeException e) {
      LOG.warn("内部校验器执行异常", e);
      errors.add(internalError(e));
    }
    try {
      consistency = new ReferenceConsistencyValidator().validate(ontology, workspace.root());
    } catch (RuntimeException e) {
      LOG.warn("一致性校验器执行异常", e);
      errors.add(internalError(e));
    }
    if (internal != null) {
      errors.addAll(internal.errors());
      warnings.addAll(internal.warnings());
    }
    if (consistency != null) {
      errors.addAll(consistency.errors());
      warnings.addAll(consistency.warnings());
    }
    return new ValidationResult(errors, warnings);
  }

  /**
   * 校验<b>一份候选内容</b>（尚未落盘）。
   *
   * <p>用于「保存前先校验」：把候选内容写到本体目录的临时副本上，
   * 加载并校验它 —— 通过才允许真正落盘。
   *
   * <p>校验器要靠读源文件算行号，所以必须真的有一份文件在磁盘上。
   * 用本体目录本身做校验会有污染风险（校验失败时临时文件残留），
   * 因此这里用<b>独立临时目录</b>，并把本体目录整体复制进去。
   *
   * @param candidatePath 候选文件的相对路径（相对本体根）
   * @param content 候选内容
   * @return 校验结果
   */
  public ValidationResult validateCandidate(String candidatePath, String content) {
    return validateCandidates(Map.of(candidatePath, content));
  }

  /**
   * 校验<b>一批候选内容</b>（尚未落盘）。
   *
   * <h2>为什么要批量</h2>
   *
   * <p><b>新增一个本体要素天然是多文件改动</b>：新文件 + {@code ontology.yaml} 里的声明
   * + {@code roles.yaml} 里的权限，三者缺一不可。
   * 而本体的校验规则又要求它们<b>同时成立</b>：
   * 文件在但没声明 → 「未被声明的文件」；声明了但文件不在 → 「引用的文件不存在」；
   * 动作的 {@code allow} 与角色的 {@code execute:} 不对齐 → 「缺少执行权」。
   *
   * <p>于是单文件保存陷入<b>鸡生蛋死锁</b>：任何一次单独保存都会因「另外两处还没改」
   * 而校验失败 —— 而另外两处也各自校验失败。三处都改不动。
   *
   * <p>批量校验把几处改动放进同一份临时副本里整体校验 ——
   * <b>要么一起通过，要么一起不通过</b>。
   *
   * @param candidates 相对路径 → 候选内容
   * @return 校验结果
   */
  public ValidationResult validateCandidates(Map<String, String> candidates) {
    List<OntologyFileChange> changes = new ArrayList<>();
    for (Map.Entry<String, String> entry : candidates.entrySet()) {
      changes.add(new OntologyFileChange(entry.getKey(), entry.getValue(), null));
    }
    return validateChanges(changes);
  }

  /**
   * 校验<b>一批改动</b>（含新建、更新、删除），尚未落盘。
   *
   * <p>删除也要一起校验 —— 删除一个动作必须同时删掉它在 {@code ontology.yaml} 里的声明，
   * 否则临时副本里会出现「声明还在但文件没了」，校验直接失败。
   *
   * @param changes 改动清单
   * @return 校验结果
   */
  public ValidationResult validateChanges(List<OntologyFileChange> changes) {
    Path tempRoot = null;
    try {
      tempRoot = Files.createTempDirectory("ontology-check-");
      copyTree(workspace.root(), tempRoot);
      applyToTempTree(tempRoot, changes);

      Ontology ontology = new OntologyLoader().load(tempRoot);
      List<ValidationError> errors = new ArrayList<>();
      List<String> warnings = new ArrayList<>();
      ValidationResult internal =
          new com.example.border.ontology.validator.OntologyValidator()
              .validate(ontology, tempRoot);
      ValidationResult consistency =
          new ReferenceConsistencyValidator().validate(ontology, tempRoot);
      errors.addAll(internal.errors());
      warnings.addAll(internal.warnings());
      errors.addAll(consistency.errors());
      warnings.addAll(consistency.warnings());
      return new ValidationResult(errors, warnings);
    } catch (com.example.border.ontology.loader.LoadException e) {
      // <b>YAML 本身写坏了</b>（语法错、未知字段）——
      // 加载器在解析阶段就抛了，根本走不到校验器。
      // 把它转成一条带行号的校验错误返回，而不是让接口报 500：
      // 「你写的这段 YAML 第几行有问题」才是用户要的信息。
      return new ValidationResult(
          List.of(syntaxError(firstCandidatePath(changes), e)), List.of());
    } catch (IOException e) {
      throw new OntologyLoadException("校验候选内容失败: " + e.getMessage(), e);
    } finally {
      deleteTree(tempRoot);
    }
  }

  /**
   * 把一批改动应用到临时副本上。
   *
   * <p>顺序：先写内容、再删文件 —— 这样同一批里「删 A 的声明」与「删 A 的文件」
   * 不会互相干扰（先删文件的话，紧接着写声明时反而找不到依据）。
   */
  private void applyToTempTree(Path tempRoot, List<OntologyFileChange> changes)
      throws IOException {
    for (OntologyFileChange change : changes) {
      if (change.operationOrDefault() == OntologyFileChange.Operation.DELETE) {
        continue;
      }
      Path target = resolveInsideTemp(tempRoot, change.path());
      Files.createDirectories(target.getParent());
      Files.writeString(
          target, change.content() == null ? "" : change.content(),
          java.nio.charset.StandardCharsets.UTF_8);
    }
    for (OntologyFileChange change : changes) {
      if (change.operationOrDefault() != OntologyFileChange.Operation.DELETE) {
        continue;
      }
      Path target = resolveInsideTemp(tempRoot, change.path());
      Files.deleteIfExists(target);
    }
  }

  /**
   * 把校验候选内容解析到临时目录内，并确认不越界。
   *
   * <p>越界检查必须在这里做 —— 候选路径来自请求，是不可信输入。
   */
  private Path resolveInsideTemp(Path tempRoot, String relativePath) {
    String cleaned = relativePath == null ? "" : relativePath.replace('\\', '/').trim();
    while (cleaned.startsWith("/")) {
      cleaned = cleaned.substring(1);
    }
    if (cleaned.isEmpty()) {
      throw new OntologyLoadException("候选文件路径不能为空");
    }
    Path target = tempRoot.resolve(cleaned).normalize();
    if (!target.startsWith(tempRoot)) {
      throw new OntologyLoadException("路径越出本体目录: " + relativePath);
    }
    return target;
  }

  /** 批量校验时，取第一个候选路径作为语法错误的位置 —— 加载器只报第一个出错文件。 */
  private static String firstCandidatePath(List<OntologyFileChange> changes) {
    return changes.isEmpty() ? "" : changes.get(0).path();
  }

  /**
   * 把加载器的异常翻译成一条校验错误。
   *
   * <p>行号来自加载器 —— 它是按物理行号报的，指向用户在编辑器里看到的那一行。
   */
  private ValidationError syntaxError(String candidatePath, LoadException e) {
    String file = e.file();
    // 加载器报的是临时目录里的绝对路径 —— 换成用户看得懂的相对路径。
    if (file != null && file.contains("ontology-check-")) {
      int marker = file.indexOf("ontology-check-");
      int slash = file.indexOf('/', marker);
      file = slash >= 0 ? file.substring(slash + 1).replace('\\', '/') : candidatePath;
    }
    // 原因：异常消息的格式是「文件:行号 - 原因」—— 取出原因部分。
    String reason = e.getMessage() == null ? "无法解析" : e.getMessage();
    int dash = reason.indexOf(" - ");
    if (dash >= 0) reason = reason.substring(dash + 3);
    return new ValidationError(
        candidatePath,
        file == null ? candidatePath : file,
        e.line(),
        "YAML 语法错误",
        reason);
  }

  /** 递归复制目录。 */
  private void copyTree(Path source, Path target) throws IOException {
    if (!Files.isDirectory(source)) {
      return;
    }
    try (var stream = Files.walk(source)) {
      for (Path path : stream.toList()) {
        Path destination = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(destination);
        } else {
          Files.createDirectories(destination.getParent());
          Files.copy(path, destination);
        }
      }
    }
  }

  /** 递归删除目录（忽略不存在）。 */
  private void deleteTree(Path directory) {
    if (directory == null || !Files.exists(directory)) {
      return;
    }
    try (var stream = Files.walk(directory)) {
      stream
          .sorted(java.util.Comparator.reverseOrder())
          .forEach(
              path -> {
                try {
                  Files.deleteIfExists(path);
                } catch (IOException ignored) {
                  // 临时目录清理失败不影响主流程 —— 操作系统会回收它。
                }
              });
    } catch (IOException ignored) {
      // 同上。
    }
  }

  /** 把加载异常翻译成人话。 */
  private String describeLoadFailure(RuntimeException e) {
    String message = e.getMessage();
    return message == null ? e.getClass().getSimpleName() : message;
  }

  /** 构造一条「校验器自身崩溃」的错误。 */
  private ValidationError internalError(RuntimeException e) {
    return new ValidationError(
        "（校验器内部）",
        ValidationError.INTERNAL_FILE,
        ValidationError.UNKNOWN_LINE,
        "校验器执行异常: " + describeLoadFailure(e),
        "这是平台自身的缺陷，请把触发时的本体内容与操作步骤反馈给开发者");
  }
}
