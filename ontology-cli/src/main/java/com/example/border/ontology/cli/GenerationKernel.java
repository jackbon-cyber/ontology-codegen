package com.example.border.ontology.cli;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.action.ActionGenerator;
import com.example.border.ontology.generator.manifest.ManifestGenerator;
import com.example.border.ontology.generator.migration.MigrationGenerator;
import com.example.border.ontology.generator.openapi.OpenApiGenerator;
import com.example.border.ontology.generator.seed.SeedGenerator;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.validator.OntologyValidator;
import com.example.border.ontology.validator.ReferenceConsistencyValidator;
import com.example.border.ontology.validator.ValidationError;
import com.example.border.ontology.validator.ValidationResult;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 本体校验与代码生成的共享执行内核。
 *
 * <p><b>为什么 CLI 要复用同一套逻辑，而不是另写一份</b>：Maven 目标
 * （{@code OntologyGenerateMojo}）与本 CLI 若各写一份生成流程，二者会随时间漂移 ——
 * 「命令行里构建」与「界面里生成」产出的代码就不再是同一份，
 * 而这正是本体驱动生成这个能力能成立的前提。
 *
 * <p>本类只做两件事：<b>校验</b>与<b>运行生成器序列</b>。
 * 校验失败时<b>不生成任何代码</b> —— 半成品生成物比没有生成物更危险，
 * 因为它会被后续编译当作有效输入。
 */
public final class GenerationKernel {

  /** 本体目录。 */
  private final Path ontologyDir;

  /** 生成物输出根目录。 */
  private final Path outputRoot;

  /** 构造执行内核。 */
  public GenerationKernel(Path ontologyDir, Path outputRoot) {
    this.ontologyDir = ontologyDir.toAbsolutePath().normalize();
    this.outputRoot = outputRoot.toAbsolutePath().normalize();
  }

  /**
   * 加载本体并跑两个校验器。
   *
   * <p>两个校验器<b>顺序执行、各自独立捕获异常</b>：一个抛异常不阻断另一个 ——
   * 使用者需要一次看全全部问题。
   *
   * @return 校验结论（本体与错误清单）
   * @throws IOException 本体加载失败时抛出
   */
  public ValidationOutcome validate() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);

    List<ValidationError> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    try {
      ValidationResult internal = new OntologyValidator().validate(ontology, ontologyDir);
      errors.addAll(internal.errors());
      warnings.addAll(internal.warnings());
    } catch (RuntimeException e) {
      errors.add(internalError("内部校验器执行异常: " + e.getMessage()));
    }

    try {
      ValidationResult consistency =
          new ReferenceConsistencyValidator().validate(ontology, ontologyDir);
      errors.addAll(consistency.errors());
      warnings.addAll(consistency.warnings());
    } catch (RuntimeException e) {
      errors.add(internalError("一致性校验器执行异常: " + e.getMessage()));
    }

    return new ValidationOutcome(ontology, errors, warnings);
  }

  /**
   * 校验通过后运行全部生成器。
   *
   * @param ontology 已加载的本体
   * @throws IOException 写出生成物失败时抛出
   */
  public void generate(Ontology ontology) throws IOException {
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));

    for (Generator generator : generators()) {
      generator.generate(ctx);
    }
  }

  /**
   * 生成器序列 —— 与 Maven 目标保持一致。
   *
   * <p><b>顺序有意义</b>：迁移脚本最先出（它决定表结构），Spring 生成器紧随（依赖对象类型），
   * Action 生成器依赖对象与关系，最后是清单（它要记录前面所有生成物的溯源）。
   */
  public static List<Generator> generators() {
    return List.of(
        new MigrationGenerator(),
        new SpringGenerator(),
        new ActionGenerator(),
        new OpenApiGenerator(),
        new SeedGenerator(),
        new ManifestGenerator());
  }

  /**
   * 构造一条归属到校验器内部的错误。
   *
   * <p>哨兵值（{@code INTERNAL_FILE} / {@code UNKNOWN_LINE}）必须在渲染时先识别 ——
   * 把它们当真实路径与行号输出会误导使用者。
   */
  private static ValidationError internalError(String reason) {
    return new ValidationError(
        "校验器", ValidationError.INTERNAL_FILE, ValidationError.UNKNOWN_LINE, reason, null);
  }

  /**
   * 渲染一条错误为可读文本。
   *
   * @param error 错误项
   * @return 单行可读描述
   */
  public static String describe(ValidationError error) {
    StringBuilder sb = new StringBuilder();
    if (ValidationError.INTERNAL_FILE.equals(error.file())) {
      sb.append("[校验器内部错误] ");
    } else {
      sb.append(error.file());
      if (error.hasLine()) {
        sb.append(':').append(error.line());
      }
      sb.append(' ');
    }
    sb.append(error.reason());
    if (error.suggestion() != null && !error.suggestion().isBlank()) {
      sb.append("（建议：").append(error.suggestion()).append("）");
    }
    return sb.toString();
  }

  /**
   * 校验结论。
   *
   * @param ontology 已加载的本体
   * @param errors 全部失败项
   * @param warnings 全部提示
   */
  public record ValidationOutcome(
      Ontology ontology, List<ValidationError> errors, List<String> warnings) {

    /** 是否通过校验。 */
    public boolean isValid() {
      return errors.isEmpty();
    }
  }

  /**
   * 把文本写到标准输出（UTF-8）。
   *
   * <p>显式指定 UTF-8：Windows 控制台默认代码页可能是 GBK，
   * 中文路径与中文提示会变成乱码。
   *
   * @param text 文本内容
   */
  public static void print(String text) {
    PrintWriter writer =
        new PrintWriter(System.out, true, StandardCharsets.UTF_8);
    writer.println(text);
    writer.flush();
  }

  /** 校验本体目录是否存在。 */
  public static boolean isValidOntologyDir(Path path) {
    return Files.isDirectory(path) && Files.isRegularFile(path.resolve("ontology.yaml"));
  }
}
