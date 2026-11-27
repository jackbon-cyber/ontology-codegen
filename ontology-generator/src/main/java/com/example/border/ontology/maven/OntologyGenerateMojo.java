package com.example.border.ontology.maven;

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
import com.example.border.ontology.validator.EventChangeRequestGenerator;
import com.example.border.ontology.validator.OntologyValidator;
import com.example.border.ontology.validator.ReferenceConsistencyValidator;
import com.example.border.ontology.validator.ValidationError;
import com.example.border.ontology.validator.ValidationResult;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

/**
 * 从本体投影出代码的 Maven 目标。
 *
 * <p>把生成器接入构建生命周期：{@code generate-sources} 阶段读取本体、校验、生成，
 * 使<b>生成物与本体的不一致无法通过构建</b>（openspec「构建期自动生成」）。
 *
 * <p><b>两个输出位置</b>（这是本目标最容易做错的地方）：
 *
 * <ul>
 *   <li><b>源码</b> —— 落在 {@code outputDir/generated/}，并把该目录加入项目的编译源根，
 *       使生成的实体 / DTO / Mapper / Action 执行器参与编译。
 *   <li><b>资源</b> —— 迁移脚本（{@code db/migration/}）、种子（{@code seed/}）、OpenAPI 与清单
 *       落在 {@code outputDir} 根下，<b>并被复制到 {@code resourceOutputDir}</b>（通常是
 *       {@code target/classes}）。后者天然在 classpath 上 —— 否则 Flyway 启动时找不到
 *       {@code classpath:db/migration} 下的脚本，数据库根本不会被初始化。
 * </ul>
 */
@Mojo(
    name = "generate",
    defaultPhase = LifecyclePhase.GENERATE_SOURCES,
    requiresDependencyResolution = ResolutionScope.COMPILE,
    threadSafe = true)
public final class OntologyGenerateMojo extends AbstractMojo {

  /** 本体目录。 */
  @Parameter(property = "ontology.dir", required = true)
  File ontologyDir;

  /** 生成物输出根目录。 */
  @Parameter(property = "ontology.outputDir", required = true)
  File outputDir;

  /**
   * 资源类生成物的落点（classpath 目录）。
   *
   * <p>留空则只生成到 {@code outputDir}，<b>资源不会进入 classpath</b> ——
   * 此时 Flyway 找不到迁移脚本。默认取 Maven 项目的 {@code target/classes}。
   */
  @Parameter(property = "ontology.resourceOutputDir")
  File resourceOutputDir;

  /** 跳过生成。 */
  @Parameter(property = "ontology.skip", defaultValue = "false")
  boolean skip;

  /** 当前项目 —— 用于把生成源码根加入编译源根。 */
  @Parameter(defaultValue = "${project}", readonly = true, required = true)
  MavenProject project;

  /**
   * 资源类产物的相对路径前缀（落在输出根下、随资源复制的那部分）。
   *
   * <p>{@code db/} 是迁移脚本、{@code seed/} 是种子数据 —— 两者都必须在 classpath 上。
   */
  private static final List<String> RESOURCE_PREFIXES = List.of("db/", "seed/");

  /**
   * 资源类产物的文件（落在输出根下、复制到 classpath 同名位置）。
   *
   * <p>{@code generation-manifest.json} 是生成物清单。
   */
  private static final List<String> RESOURCE_FILES = List.of("generation-manifest.json");

  /**
   * 需要<b>改写落点</b>的资源：源路径 → classpath 目标路径。
   *
   * <p>{@code generated/openapi.yaml} 是 OpenAPI 契约 —— 它与 Java 源码同在 {@code generated/}
   * 下，但它是<b>资源</b>不是源码。复制到 classpath 根的 {@code openapi.yaml}，
   * 运行时用 {@code classpath:openapi.yaml} 就能读到。
   */
  private static final java.util.Map<String, String> RELOCATED_RESOURCES =
      java.util.Map.of("generated/openapi.yaml", "openapi.yaml");

  /** 事件变更申请单相对输出根的路径。 */
  private static final String EVENT_REQUEST_PATH = "docs/event-change-requests.md";

  @Override
  public void execute() throws MojoExecutionException {
    if (skip) {
      getLog().info("本体代码生成已跳过（ontology.skip=true）");
      return;
    }
    Path ontologyPath = ontologyDir == null ? null : ontologyDir.toPath();
    if (ontologyPath == null || !Files.isDirectory(ontologyPath)) {
      getLog().info("本体目录不存在，跳过代码生成: " + ontologyPath);
      return;
    }

    Path output = outputDir.toPath().toAbsolutePath().normalize();
    Path resources =
        resourceOutputDir == null
            ? defaultResourceOutputDir()
            : resourceOutputDir.toPath().toAbsolutePath().normalize();

    Ontology ontology;
    try {
      ontology = new OntologyLoader().load(ontologyPath);
    } catch (RuntimeException e) {
      throw new MojoExecutionException("本体加载失败: " + e.getMessage(), e);
    }

    validate(ontology, ontologyPath);

    GeneratorContext ctx;
    try {
      ctx =
          new GeneratorContext(
              ontology,
              ontologyPath,
              output,
              ontology.version(),
              GeneratorContext.computeContentHash(ontologyPath));
    } catch (IOException e) {
      throw new MojoExecutionException("本体内容哈希计算失败: " + e.getMessage(), e);
    }

    runGenerators(ctx);
    copyResourcesToClasspath(output, resources);
    addCompileSourceRoot(output.resolve("generated"));
    writeEventChangeRequest(ontology, output);

    getLog().info("本体代码生成完成，输出目录: " + output);
  }

  // ------------------------------------------------------------------
  // 校验
  // ------------------------------------------------------------------

  /**
   * 跑两个校验器并合并错误。
   *
   * <p><b>顺序执行、各自独立捕获异常</b>：一个校验器抛异常不阻断另一个 ——
   * 一个本体可能同时有两类错误，使用者需要一次看全。错误<b>全部保留不截断</b>，
   * 且两类错误<b>来源可区分</b>（内部校验 vs 一致性校验）。
   */
  private void validate(Ontology ontology, Path ontologyPath) throws MojoExecutionException {
    List<ValidationError> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    ValidationResult internal = null;
    ValidationResult consistency = null;

    try {
      internal = new OntologyValidator().validate(ontology, ontologyPath);
    } catch (RuntimeException e) {
      getLog().error("内部校验器执行异常: " + e.getMessage());
      errors.add(internalError("内部校验器执行异常: " + e.getMessage()));
    }
    try {
      consistency = new ReferenceConsistencyValidator().validate(ontology, ontologyPath);
    } catch (RuntimeException e) {
      getLog().error("一致性校验器执行异常: " + e.getMessage());
      errors.add(internalError("一致性校验器执行异常: " + e.getMessage()));
    }

    if (internal != null) {
      errors.addAll(internal.errors());
      warnings.addAll(internal.warnings());
    }
    if (consistency != null) {
      errors.addAll(consistency.errors());
      warnings.addAll(consistency.warnings());
    }

    // 提示不构成失败 —— 但必须呈现给使用者。
    for (String warning : warnings) {
      getLog().warn("[警告] " + warning);
    }

    if (!errors.isEmpty()) {
      throw new MojoExecutionException(renderErrors(errors));
    }
  }

  /** 渲染错误清单；两类错误的来源可区分。 */
  private String renderErrors(List<ValidationError> errors) {
    StringBuilder sb = new StringBuilder();
    sb.append("本体校验未通过，共 ").append(errors.size()).append(" 项问题：\n");
    for (ValidationError error : errors) {
      sb.append("  - ").append(describe(error)).append('\n');
    }
    sb.append("校验失败，不生成任何代码。请修正本体后重新构建。");
    return sb.toString();
  }

  /**
   * 描述一条错误。
   *
   * <p><b>哨兵值必须先识别</b>：{@link ValidationError#INTERNAL_FILE} 不是路径，
   * {@link ValidationError#UNKNOWN_LINE} 不是真实行号 —— 把它们当路径 / 行号输出会误导使用者。
   */
  private String describe(ValidationError error) {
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
      sb.append("（建议：").append(error.suggestion()).append('）');
    }
    return sb.toString();
  }

  /** 构造一条归属到校验器内部的错误。 */
  private static ValidationError internalError(String reason) {
    return new ValidationError(
        "校验器", ValidationError.INTERNAL_FILE, ValidationError.UNKNOWN_LINE, reason, null);
  }

  // ------------------------------------------------------------------
  // 生成
  // ------------------------------------------------------------------

  /** 依次运行全部生成器。 */
  private void runGenerators(GeneratorContext ctx) throws MojoExecutionException {
    List<Generator> generators =
        List.of(
            new MigrationGenerator(),
            new SpringGenerator(),
            new ActionGenerator(),
            new OpenApiGenerator(),
            new SeedGenerator(),
            new ManifestGenerator());
    for (Generator generator : generators) {
      try {
        generator.generate(ctx);
        getLog().info("生成器 " + generator.name() + " 完成");
      } catch (IOException | RuntimeException e) {
        throw new MojoExecutionException(
            "生成器 " + generator.name() + " 失败: " + e.getMessage(), e);
      }
    }
  }

  // ------------------------------------------------------------------
  // 资源与编译源根
  // ------------------------------------------------------------------

  /**
   * 把资源类产物复制到 classpath 目录。
   *
   * <p>这一步是「Flyway 能找到迁移脚本」的前提 —— 生成目录默认不在 classpath 上，
   * 资源必须落到 {@code target/classes} 才能被运行时读到。
   */
  private void copyResourcesToClasspath(Path output, Path resources) throws MojoExecutionException {
    try {
      for (String prefix : RESOURCE_PREFIXES) {
        Path source = output.resolve(prefix);
        if (Files.isDirectory(source)) {
          copyTree(source, resources.resolve(prefix));
        }
      }
      for (String name : RESOURCE_FILES) {
        Path source = output.resolve(name);
        if (Files.isRegularFile(source)) {
          Path target = resources.resolve(name);
          Files.createDirectories(target.getParent());
          Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
      }
      for (java.util.Map.Entry<String, String> entry : RELOCATED_RESOURCES.entrySet()) {
        Path source = output.resolve(entry.getKey());
        if (Files.isRegularFile(source)) {
          Path target = resources.resolve(entry.getValue());
          Files.createDirectories(target.getParent());
          Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
      }
    } catch (IOException e) {
      throw new MojoExecutionException("资源复制到 classpath 目录失败: " + e.getMessage(), e);
    }
  }

  /** 递归复制目录。 */
  private static void copyTree(Path source, Path target) throws IOException {
    Files.walkFileTree(
        source,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
              throws IOException {
            Files.createDirectories(target.resolve(source.relativize(dir).toString()));
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
            Files.copy(
                file,
                target.resolve(source.relativize(file).toString()),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return FileVisitResult.CONTINUE;
          }
        });
  }

  /**
   * 把生成源码根加入项目的编译源根。
   *
   * <p>不加则生成的实体 / DTO / Mapper 不会参与编译 —— Controller 注入的 Mapper 就没有实现类。
   */
  private void addCompileSourceRoot(Path generatedRoot) {
    if (project != null && Files.isDirectory(generatedRoot)) {
      project.addCompileSourceRoot(generatedRoot.toString());
      getLog().info("已把生成源码根加入编译源根: " + generatedRoot);
    }
  }

  /** 默认的 classpath 目录：Maven 项目的 {@code target/classes}。 */
  private Path defaultResourceOutputDir() {
    if (project != null && project.getBuild() != null && project.getBuild().getDirectory() != null) {
      return Path.of(project.getBuild().getDirectory(), "classes").toAbsolutePath().normalize();
    }
    return outputDir.toPath().toAbsolutePath().normalize().resolve("classes");
  }

  // ------------------------------------------------------------------
  // 事件变更申请单
  // ------------------------------------------------------------------

  /**
   * 写事件变更申请单。
   *
   * <p><b>路径基准</b>：落在输出根下的 {@code docs/} 目录 —— 与其它生成物同处一个输出根，
   * 因此随构建产物一起落在 {@code target/} 内、不会污染源码树。
   */
  private void writeEventChangeRequest(Ontology ontology, Path output) {
    Path target = output.resolve(EVENT_REQUEST_PATH);
    boolean created = new EventChangeRequestGenerator().generate(ontology, target);
    if (created) {
      getLog().info("事件变更申请单已生成: " + target);
    } else {
      getLog().info("本体未使用待新增事件，不生成事件变更申请单");
    }
  }

  /** 本体目录的 {@link File} 视图（测试与 Maven 注入共用）。 */
  public File ontologyDirFile() {
    return ontologyDir;
  }
}
