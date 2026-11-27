package com.example.border.ontology.generator.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.openapi.OpenApiGenerator;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spring 生成器的契约测试。
 *
 * <p>七条断言对应 openspec 的「对象类型的代码投影」「关系类型的代码投影」
 * 「生成物的溯源标记」「扩展点保护」四项要求。
 */
class SpringGeneratorTest {

  /** 生成物中的溯源首行必须含 64 位十六进制哈希。 */
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  /** Crockford Base32 字母表 —— 排除 I、L、O、U。 */
  private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

  /** ULID 长度：48 位时间戳（10 字符）+ 80 位随机数（16 字符）。 */
  private static final int ULID_LENGTH = 26;

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  /** 用户手写的扩展点文件（生成器永不触碰）。 */
  private Path extensionFile;

  /** 生成目录内的扩展点文件（生成器同样永不触碰）。 */
  private Path generatedExtensionFile;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                SpringGeneratorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("ontology").toAbsolutePath().normalize();
  }

  @BeforeEach
  void seedUserOwnedFiles() throws IOException {
    extensionFile = outputRoot.resolve("extension/HandwrittenService.java");
    Files.createDirectories(extensionFile.getParent());
    Files.writeString(
        extensionFile,
        "// 用户手写代码，生成器不得触碰\npackage com.example.border.app.extension;\n"
            + "public class HandwrittenService {}\n",
        StandardCharsets.UTF_8);

    generatedExtensionFile = outputRoot.resolve("generated/extension/AlsoHandwritten.java");
    Files.createDirectories(generatedExtensionFile.getParent());
    Files.writeString(
        generatedExtensionFile,
        "// 用户手写代码，生成器不得触碰\npackage com.example.border.app.extension;\n"
            + "public class AlsoHandwritten {}\n",
        StandardCharsets.UTF_8);
  }

  private GeneratorContext context() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    return new GeneratorContext(
        ontology,
        ontologyDir,
        outputRoot,
        ontology.version(),
        GeneratorContext.computeContentHash(ontologyDir));
  }

  private void generate() throws IOException {
    new SpringGenerator().generate(context());
  }

  private String read(String relative) throws IOException {
    return Files.readString(outputRoot.resolve(relative), StandardCharsets.UTF_8);
  }

  private List<String> generatedJavaFiles() throws IOException {
    try (var stream = Files.walk(outputRoot.resolve("generated"))) {
      return stream
          .filter(p -> p.getFileName().toString().endsWith(".java"))
          .map(p -> outputRoot.relativize(p).toString().replace('\\', '/'))
          .sorted()
          .toList();
    }
  }

  @Test
  @DisplayName("断言 1：实体含 @Id 主键与共享属性字段")
  void entityHasIdAndSharedProperties() throws IOException {
    generate();
    String entity = read("generated/com/example/border/app/entity/VesselEntity.java");

    assertThat(entity).contains("@Id");
    assertThat(entity).contains("private String id;");
    assertThat(entity).contains("tenant_id");
    assertThat(entity).contains("object_version");
  }

  @Test
  @DisplayName("断言 2：identityKeys 落为组合唯一约束")
  void identityKeysBecomeUniqueConstraint() throws IOException {
    generate();
    String entity = read("generated/com/example/border/app/entity/ControlOrderEntity.java");

    assertThat(entity).contains("@Table(");
    assertThat(entity).contains("uniqueConstraints");
    assertThat(entity).contains("@UniqueConstraint");
    assertThat(entity).contains("uk_otp_control_order_order_code_vessel_id");
    assertThat(entity).contains("\"order_code\", \"vessel_id\"");
  }

  @Test
  @DisplayName("断言 3：many_to_one 在 source 侧生成指向 target 的字段")
  void manyToOneGeneratesFieldOnSource() throws IOException {
    generate();
    String entity = read("generated/com/example/border/app/entity/ControlOrderEntity.java");

    assertThat(entity).contains("@ManyToOne");
    assertThat(entity).contains("belongsToWard");
    assertThat(entity).contains("WardEntity");
  }

  @Test
  @DisplayName("断言 4：many_to_many 的中间表名等于 joinTable 声明值")
  void manyToManyJoinTableNameMatchesDeclaration() throws IOException {
    generate();
    String joinTableEntity =
        read("generated/com/example/border/app/entity/TaskEvidenceLinkEntity.java");

    assertThat(joinTableEntity).contains("task_evidence_link");
    assertThat(joinTableEntity).contains("@Table(name = \"task_evidence_link\"");
  }

  @Test
  @DisplayName("断言 5：生成文件首行含溯源标记")
  void firstLineCarriesProvenanceHeader() throws IOException {
    generate();
    Path entity = outputRoot.resolve("generated/com/example/border/app/entity/VesselEntity.java");
    String firstLine = Files.readAllLines(entity, StandardCharsets.UTF_8).get(0);

    assertThat(firstLine).contains("// GENERATED");
    assertThat(firstLine).contains("object-types/vessel.yaml");
    assertThat(firstLine).contains("0.1.0");
    assertThat(SHA256.matcher(firstLine).find()).isTrue();
  }

  @Test
  @DisplayName("断言 6：extension 目录下的用户文件逐字节不变")
  void extensionFilesAreUntouched() throws IOException {
    byte[] before = Files.readAllBytes(extensionFile);
    byte[] beforeGenerated = Files.readAllBytes(generatedExtensionFile);

    generate();

    assertThat(Files.readAllBytes(extensionFile)).isEqualTo(before);
    assertThat(Files.readAllBytes(generatedExtensionFile)).isEqualTo(beforeGenerated);
    // 生成器照常产出 —— 「不覆盖」不等于「不生成」。
    assertThat(generatedJavaFiles()).isNotEmpty();
  }

  @Test
  @DisplayName("断言 7：生成源码不含业务逻辑占位标记")
  void generatedSourcesHaveNoPlaceholderMarker() throws IOException {
    generate();

    for (String relative : generatedJavaFiles()) {
      String content = read(relative);
      assertThat(content).doesNotContain("TODO: 业务逻辑待补");
    }
  }

  @Test
  @DisplayName("OpenAPI 契约含 Action 的 outcome 分支说明")
  void openApiDescribesOutcomeBranches() throws IOException {
    new OpenApiGenerator().generate(context());
    String openapi = read("generated/openapi.yaml");

    assertThat(openapi).contains("openapi: 3.0.3");
    assertThat(openapi).contains("/api/v1/actions/submitInspectionResult");
    assertThat(openapi).contains("HIT");
    assertThat(openapi).contains("MISS");
    assertThat(openapi).contains("otp.task.completed");
  }

  @Test
  @DisplayName("OpenAPI 契约只给有写权限的对象标出写端点")
  void openApiDocumentsWriteEndpointsOnlyForWritableObjects() throws IOException {
    new OpenApiGenerator().generate(context());
    String openapi = read("generated/openapi.yaml");

    // 有写权限的查验任务：契约里出现写端点，并写明所需的 write 权限。
    assertThat(openapi).contains("write:otp_inspection_task");
    assertThat(openapi).contains("createotpInspectionTask");
    assertThat(openapi).contains("updateotpInspectionTask");
    assertThat(openapi).contains("deleteotpInspectionTask");
    // 无写权限的布控指令：契约里不得出现可绕过的写端点。
    assertThat(openapi).doesNotContain("write:otp_control_order");
  }

  // ------------------------------------------------------------------
  // I-1：ULID 主键
  // ------------------------------------------------------------------

  @Test
  @DisplayName("I-1：生成 support/UlidGenerator.java 且带溯源标记")
  void ulidGeneratorIsGeneratedWithProvenance() throws IOException {
    generate();

    String ulid = read("generated/com/example/border/app/support/UlidGenerator.java");
    String firstLine = ulid.lines().findFirst().orElse("");

    assertThat(ulid).contains("package com.example.border.app.support;");
    assertThat(ulid).contains("public static String newUlid()");
    assertThat(firstLine).contains("// GENERATED");
    assertThat(firstLine).contains("hash: ");
    assertThat(SHA256.matcher(firstLine).find()).isTrue();
  }

  @Test
  @DisplayName("I-1：Service 调用 UlidGenerator 而非 UUID 变通实现")
  void controllerUsesUlidGenerator() throws IOException {
    generate();
    // 主键赋值属于写操作，落��� Service 层（P8 之后 Controller 不再碰 Repository）。
    String service = read("generated/com/example/border/app/service/ControlOrderService.java");

    assertThat(service).contains("import com.example.border.app.support.UlidGenerator;");
    assertThat(service).contains("UlidGenerator.newUlid()");
    assertThat(service).doesNotContain("UUID.randomUUID");
  }

  @Test
  @DisplayName("I-1：ULID 值为 26 字符 Crockford Base32，前 10 字符可解码出生成时刻的时间戳")
  void ulidValueHasCorrectFormatAndDecodableTimestamp() throws IOException {
    generate();

    String ulid = newUlidFromGeneratedSource();

    assertThat(ulid).hasSize(ULID_LENGTH);
    assertThat(ulid).matches("[" + CROCKFORD + "]{26}");
    // 排除 I / L / O / U —— Crockford 字母表的核心约束。
    assertThat(ulid).doesNotContain("I").doesNotContain("L").doesNotContain("O").doesNotContain("U");

    long decoded = decodeTimestamp(ulid);
    long now = System.currentTimeMillis();
    assertThat(Math.abs(now - decoded)).isLessThan(5 * 60 * 1000L);
  }

  @Test
  @DisplayName("I-1：多次生成的 ULID 互不相同")
  void ulidValuesAreUnique() throws IOException {
    generate();

    String first = newUlidFromGeneratedSource();
    String second = newUlidFromGeneratedSource();

    assertThat(first).isNotEqualTo(second);
    // 同一毫秒内也必须不同（80 位随机数兜底）。
    assertThat(decodeTimestamp(first)).isPositive();
    assertThat(decodeTimestamp(second)).isPositive();
  }

  /**
   * 编译<b>真正生成的</b> {@code UlidGenerator.java} 并调用其 {@code newUlid()}。
   *
   * <p>这样断言的是交付物本身，而不是模板的副本 —— 生成器若写错编码，失败点直接落在
   * 「生成的类编译不过」或「生成的值格式不对」上。
   */
  private String newUlidFromGeneratedSource() throws IOException {
    Path source = outputRoot.resolve("generated/com/example/border/app/support/UlidGenerator.java");
    Path classes = Files.createTempDirectory("ulid-classes");
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    if (compiler == null) {
      throw new IllegalStateException("当前 JDK 不含 javac，无法编译生成的 ULID 生成器");
    }
    int exit =
        compiler.run(null, null, null, "-d", classes.toString(), source.toString());
    if (exit != 0) {
      throw new IllegalStateException("生成的 UlidGenerator.java 编译失败，退出码 " + exit);
    }
    try (var loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, null)) {
      Class<?> clazz = loader.loadClass("com.example.border.app.support.UlidGenerator");
      Method newUlid = clazz.getMethod("newUlid");
      return (String) newUlid.invoke(null);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("调用生成的 UlidGenerator.newUlid() 失败", e);
    }
  }

  /** ULID 前 10 字符 → 48 位毫秒时间戳（Crockford Base32 反向解码）。 */
  private static long decodeTimestamp(String ulid) {
    long timestamp = 0;
    for (int i = 0; i < 10; i++) {
      int digit = CROCKFORD.indexOf(ulid.charAt(i));
      if (digit < 0) {
        throw new IllegalArgumentException("字符 " + ulid.charAt(i) + " 不在 Crockford 字母表内");
      }
      timestamp = (timestamp << 5) | digit;
    }
    return timestamp;
  }

  // ------------------------------------------------------------------
  // I-3 / I-4：one_to_many 的外键方向
  // ------------------------------------------------------------------

  @Test
  @DisplayName("I-4：one_to_many 的外键落在 source 侧实体（otp_control_order）")
  void oneToManyForeignKeyLandsOnSourceSide() throws IOException {
    generate();
    String source = read("generated/com/example/border/app/entity/ControlOrderEntity.java");

    // source 侧持外键：@ManyToOne + @JoinColumn。
    assertThat(source).contains("@ManyToOne");
    assertThat(source).contains("@JoinColumn(name = \"generates_task_id\")");
    assertThat(source).contains("private InspectionTaskEntity generatesTask;");
  }

  @Test
  @DisplayName("I-4：one_to_many 的 target 侧只有纯反向集合，不含 @JoinColumn")
  void oneToManyTargetSideIsPureReverseCollection() throws IOException {
    generate();
    String target = read("generated/com/example/border/app/entity/InspectionTaskEntity.java");

    assertThat(target).contains("@OneToMany");
    assertThat(target).contains("@OneToMany(mappedBy = \"generatesTask\")");
    assertThat(target).contains("private List<ControlOrderEntity> generatesTask");
    // target 侧不得持外键 —— 外键列在 source 表。
    assertThat(target).doesNotContain("@JoinColumn");
    assertThat(target).doesNotContain("generates_task_id");
  }

  @Test
  @DisplayName("I-3：linkForeignKeyTable 对 one_to_many 返回 source 表")
  void linkForeignKeyTableReturnsSourceForOneToMany() {
    LinkTypeDef link =
        new LinkTypeDef(
            "GENERATES_TASK",
            "生成任务",
            null,
            "otp_control_order",
            "otp_inspection_task",
            "one_to_many",
            null,
            null,
            Map.of(),
            "link-types/relations.yaml");

    assertThat(SpringGenerator.linkForeignKeyTable(link)).isEqualTo("otp_control_order");
  }

  @Test
  @DisplayName("I-3：配对的 many_to_one 不重复生成外键列")
  void pairedManyToOneDoesNotDuplicateForeignKey() {
    // 一对互相配对的关系：one_to_many(S→T) 与 many_to_one(T→S)。
    LinkTypeDef oneToMany =
        new LinkTypeDef(
            "GENERATES_TASK",
            null,
            null,
            "otp_control_order",
            "otp_inspection_task",
            "one_to_many",
            "TASK_OF_ORDER",
            null,
            Map.of(),
            "link-types/relations.yaml");
    LinkTypeDef manyToOne =
        new LinkTypeDef(
            "TASK_OF_ORDER",
            null,
            null,
            "otp_inspection_task",
            "otp_control_order",
            "many_to_one",
            "GENERATES_TASK",
            null,
            Map.of(),
            "link-types/relations.yaml");

    RelationPlan plan = RelationPlan.of(List.of(oneToMany, manyToOne));

    assertThat(plan.ownsForeignKey(oneToMany)).isTrue();
    // 配对的 many_to_one 不持外键 —— 同一关系只能有一个外键列。
    assertThat(plan.ownsForeignKey(manyToOne)).isFalse();
    assertThat(plan.foreignKeyTable(manyToOne)).isEqualTo("otp_control_order");
    assertThat(plan.foreignKeyTable(oneToMany)).isEqualTo("otp_control_order");
    assertThat(plan.foreignKeyColumn(oneToMany)).isEqualTo("generates_task_id");
    assertThat(plan.foreignKeyColumn(manyToOne)).isEqualTo("generates_task_id");
    assertThat(plan.foreignKeyOwners()).hasSize(1);
  }

  // ------------------------------------------------------------------
  // I-2：DTO 映射用 MapStruct
  // ------------------------------------------------------------------

  @Test
  @DisplayName("I-2：生成 mapper/<实体名>Mapper.java 且带 @Mapper 与 componentModel = \"spring\"")
  void mapperInterfaceIsGeneratedWithSpringComponentModel() throws IOException {
    generate();

    String mapper = read("generated/com/example/border/app/mapper/ControlOrderMapper.java");

    assertThat(mapper).contains("package com.example.border.app.mapper;");
    assertThat(mapper).contains("import org.mapstruct.Mapper;");
    assertThat(mapper).contains("componentModel = \"spring\"");
    assertThat(mapper).contains("public interface ControlOrderMapper {");
  }

  @Test
  @DisplayName("I-5：生成的 mapper 必须带 unmappedTargetPolicy = ERROR（未映射目标属性 = 编译失败）")
  void mapperUsesStrictUnmappedTargetPolicy() throws IOException {
    generate();

    String mapper = read("generated/com/example/border/app/mapper/ControlOrderMapper.java");

    // MapStruct 默认是 WARN —— 漏项只产生 warning，会被编译日志淹没。
    // 显式声明 ERROR 才能让「实体与 mapper 不一致」在构建期暴露。
    assertThat(mapper).contains("import org.mapstruct.ReportingPolicy;");
    assertThat(mapper).contains("unmappedTargetPolicy = ReportingPolicy.ERROR");
  }

  @Test
  @DisplayName("I-2：mapper 接口的方法签名覆盖实体→DTO 与 DTO→实体双向映射")
  void mapperCoversBothMappingDirections() throws IOException {
    generate();

    String mapper = read("generated/com/example/border/app/mapper/ControlOrderMapper.java");

    // 实体 → DTO。
    assertThat(mapper).contains("ControlOrderDto toDto(ControlOrderEntity entity);");
    // DTO → 实体（新建）。
    assertThat(mapper).contains("ControlOrderEntity toEntity(ControlOrderDto dto);");
    // DTO → 实体（原地更新，MapStruct 的 @MappingTarget 语义要求可变 JavaBean）。
    assertThat(mapper).contains("import org.mapstruct.MappingTarget;");
    assertThat(mapper)
        .contains("void update(ControlOrderDto dto, @MappingTarget ControlOrderEntity entity);");
  }

  @Test
  @DisplayName("I-2：生成物不含手写的静态映射方法（fromEntity / applyTo）")
  void generatedSourcesHaveNoHandwrittenStaticMappingMethods() throws IOException {
    generate();

    for (String relative : generatedJavaFiles()) {
      String content = read(relative);
      assertThat(content).doesNotContain("fromEntity");
      assertThat(content).doesNotContain("applyTo");
    }
  }

  @Test
  @DisplayName("I-2：Controller 注入 mapper 而非调用静态映射方法")
  void controllerInjectsMapperInsteadOfStaticMapping() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    // P8 之后 Controller 不再持有 mapper —— 实体 ↔ DTO 的映射由 Service 侧承担。
    // 这里断言「Controller 里没有静态映射方法」，映射职责改由 Service 承担。
    assertThat(controller).doesNotContain("fromEntity(");
    assertThat(controller).doesNotContain("applyTo(");
    assertThat(controller).doesNotContain("::fromEntity");
  }

  @Test
  @DisplayName("I-2：Service 注入 mapper 完成实体 ↔ DTO 映射（不手写静态映射）")
  void serviceInjectsMapperForEntityDtoMapping() throws IOException {
    generate();
    String service = read("generated/com/example/border/app/service/ControlOrderService.java");

    // 构造器注入 mapper。
    assertThat(service).contains("import com.example.border.app.mapper.ControlOrderMapper;");
    assertThat(service).contains("private final ControlOrderMapper mapper;");
    assertThat(service).contains("ControlOrderMapper mapper) {");
    // 通过 mapper 完成映射。
    assertThat(service).contains("mapper.toDto(");
    assertThat(service).contains("mapper.toEntity(");
    assertThat(service).contains("mapper.update(");
    // 不调用静态映射方法。
    assertThat(service).doesNotContain("fromEntity(");
    assertThat(service).doesNotContain("applyTo(");
    assertThat(service).doesNotContain("::fromEntity");
  }

  @Test
  @DisplayName("I-2：Controller 的出参转换走 mapper（不直接返回实体）")
  void controllerMapsEntityToDtoViaMapper() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    // 列表与详情都经 Service 返回 DTO —— Controller 不得把实体直接吐出去。
    assertThat(controller).contains("Page<ControlOrderDto>");
    assertThat(controller).contains("ResponseEntity<ControlOrderDto>");
    assertThat(controller).doesNotContain("ResponseEntity<ControlOrderEntity>");
  }

  @Test
  @DisplayName("I-2：DTO 是 Lombok @Data 可变 JavaBean（无参构造 + getter/setter 形态访问器）")
  void dtoIsMutableLombokDataBean() throws IOException {
    generate();
    String dto = read("generated/com/example/border/app/dto/ControlOrderDto.java");

    // @Data 注解与 import。
    assertThat(dto).contains("import lombok.Data;");
    assertThat(dto).contains("@Data");
    // 可变 JavaBean 的三个前提：无参构造 + getter + setter。
    assertThat(dto).contains("public ControlOrderDto() {}");
    assertThat(dto).contains("public String getOrderCode() {");
    assertThat(dto).contains("public void setOrderCode(String orderCode) {");
    // 不再是 record。
    assertThat(dto).doesNotContain("public record");
    // 字段名与类型保持不变。
    assertThat(dto).contains("private String orderCode;");
    assertThat(dto).contains("private Integer objectVersion;");
    assertThat(dto).contains("private LocalDateTime createdAt;");
  }

  @Test
  @DisplayName("I-2：DTO 保持原有字段全集（自身属性 + 共享属性）与类型映射")
  void dtoKeepsAllPropertiesAndTypeMapping() throws IOException {
    generate();
    String dto = read("generated/com/example/border/app/dto/ControlOrderDto.java");

    // 自身属性 + 共享属性。
    assertThat(dto).contains("private String orderCode;");
    assertThat(dto).contains("private String vesselId;");
    assertThat(dto).contains("private String tenantId;");
    assertThat(dto).contains("private String sourceSystem;");
    assertThat(dto).contains("private String sourceRecordId;");
    assertThat(dto).contains("private LocalDateTime validFrom;");
    assertThat(dto).contains("private LocalDateTime validTo;");
    assertThat(dto).contains("private Integer objectVersion;");
    assertThat(dto).contains("private LocalDateTime createdAt;");
    assertThat(dto).contains("private LocalDateTime updatedAt;");
    // 类型映射：string→String / integer→Integer / datetime→LocalDateTime。
    assertThat(dto).contains("import java.time.LocalDateTime;");
    assertThat(dto).doesNotContain("import java.math.BigDecimal;");
  }

  @Test
  @DisplayName("I-2：mapper 接口走同一条写盘路径 —— 带溯源标记")
  void mapperInterfaceCarriesProvenanceHeader() throws IOException {
    generate();
    Path mapper =
        outputRoot.resolve("generated/com/example/border/app/mapper/ControlOrderMapper.java");
    String firstLine = Files.readAllLines(mapper, StandardCharsets.UTF_8).get(0);

    assertThat(firstLine).contains("// GENERATED");
    assertThat(firstLine).contains("object-types/control-order.yaml");
    assertThat(firstLine).contains("0.1.0");
    assertThat(SHA256.matcher(firstLine).find()).isTrue();
  }

  @Test
  @DisplayName("I-2：mapper 只映射自身属性 —— 关系字段与主键被显式忽略")
  void mapperIgnoresRelationshipAndIdProperties() throws IOException {
    generate();
    String mapper = read("generated/com/example/border/app/mapper/ControlOrderMapper.java");

    // 主键不由 DTO 决定（Controller 用 UlidGenerator 赋值）。
    assertThat(mapper).contains("@Mapping(target = \"id\", ignore = true)");
    // 关系字段不在 DTO 上 —— 必须忽略，否则 MapStruct 编译期报错。
    assertThat(mapper).contains("@Mapping(target = \"belongsToWard\", ignore = true)");
    assertThat(mapper).contains("@Mapping(target = \"generatesTask\", ignore = true)");
  }

  // ------------------------------------------------------------------
  // P8：三层架构 —— Controller 不得直连 Repository
  // ------------------------------------------------------------------

  @Test
  @DisplayName("P8：生成 service/<实体名>Service.java，事务边界在 Service 上")
  void serviceLayerIsGeneratedWithTransactionBoundary() throws IOException {
    generate();
    String service = read("generated/com/example/border/app/service/ControlOrderService.java");

    assertThat(service).contains("package com.example.border.app.service;");
    assertThat(service).contains("import org.springframework.stereotype.Service;");
    assertThat(service).contains("@Service");
    // 写操作的事务边界必须在 Service —— Controller 不带事务。
    assertThat(service).contains("import org.springframework.transaction.annotation.Transactional;");
    assertThat(service).contains("@Transactional");
    // Service 只依赖 Repository 与 Mapper，不反向依赖 Controller。
    assertThat(service).contains("import com.example.border.app.repository.ControlOrderRepository;");
    assertThat(service).doesNotContain(".controller.");
  }

  @Test
  @DisplayName("P8：Controller 只注入 Service，不得注入 Repository")
  void controllerDependsOnServiceNotRepository() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    assertThat(controller).contains("import com.example.border.app.service.ControlOrderService;");
    assertThat(controller).contains("private final ControlOrderService service;");
    // 关键约束：不得直连 Repository。
    assertThat(controller).doesNotContain("ControlOrderRepository");
    assertThat(controller).doesNotContain("import com.example.border.app.repository.");
    // 也不得在 Controller 上挂事务 —— 事务边界归 Service。
    assertThat(controller).doesNotContain("@Transactional");
  }

  @Test
  @DisplayName("P8 自检：把 Service 换成 Repository 会让分层断言变红（证明断言不是空跑）")
  void controllerDirectlyUsingRepositoryWouldBreakTheAssertion() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    // 构造一个「违反分层」的变体：把 Service 换成 Repository。
    String violating =
        controller
            .replace("import com.example.border.app.service.ControlOrderService;",
                "import com.example.border.app.repository.ControlOrderRepository;")
            .replace("ControlOrderService", "ControlOrderRepository");

    // 原版满足分层约束。
    assertThat(controller).contains("ControlOrderService");
    assertThat(controller).doesNotContain("ControlOrderRepository");
    // 变体确实触发了被禁止的写法 —— 本断言检测的正是这个形态。
    assertThat(violating).contains("ControlOrderRepository");
    assertThat(violating).doesNotContain("ControlOrderService");
  }

  // ------------------------------------------------------------------
  // P5：列表接口必须分页
  // ------------------------------------------------------------------

  @Test
  @DisplayName("P5：列表接口走 Pageable，返回 Page<Dto>")
  void listEndpointIsPaginated() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    assertThat(controller).contains("import org.springframework.data.domain.Page;");
    assertThat(controller).contains("import org.springframework.data.domain.Pageable;");
    assertThat(controller).contains("public Page<ControlOrderDto> list(Pageable pageable)");
    // 无界列表是 OOM 的直接来源。
    assertThat(controller).doesNotContain("findAll()");
    assertThat(controller).doesNotContain("List<ControlOrderDto> list(");
  }

  @Test
  @DisplayName("P5：Service 的列表查询走分页")
  void serviceListUsesPaginatedRepositoryCall() throws IOException {
    generate();
    String service = read("generated/com/example/border/app/service/ControlOrderService.java");

    assertThat(service).contains("public Page<ControlOrderDto> list(Pageable pageable)");
    assertThat(service).contains("repository.findAll(pageable)");
    assertThat(service).doesNotContain("repository.findAll()");
  }

  // ------------------------------------------------------------------
  // P6：入参必须过 Bean Validation
  // ------------------------------------------------------------------

  @Test
  @DisplayName("P6：Controller 的写接口带 @Valid @RequestBody")
  void writeEndpointsUseBeanValidation() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/InspectionTaskController.java");

    assertThat(controller).contains("import jakarta.validation.Valid;");
    assertThat(controller).contains("@Valid @RequestBody");
    // @Valid 没有约束注解就是形同虚设 —— DTO 上必须有。
    String dto = read("generated/com/example/border/app/dto/InspectionTaskDto.java");
    assertThat(dto).contains("import jakarta.validation.constraints.NotNull;");
    assertThat(dto).contains("@NotNull");
  }

  @Test
  @DisplayName("P6：自动填充属性不加 @NotNull（否则正常创建也会被拒）")
  void autoFilledPropertiesAreNotRequired() throws IOException {
    generate();
    String dto = read("generated/com/example/border/app/dto/ControlOrderDto.java");

    // created_at / updated_at 是 auto: now —— 由框架兜底，不能要求调用方传。
    assertThat(dto).contains("private LocalDateTime createdAt;");
    // tenant_id 有 default，source_system 有 default —— 仍属必填。
    // 断言自动时间戳字段前没有紧邻的 @NotNull。
    assertThat(dto).doesNotContain("@NotNull\n    private LocalDateTime createdAt;");
    assertThat(dto).doesNotContain("@NotNull\n    private LocalDateTime updatedAt;");
  }

  // ------------------------------------------------------------------
  // P7：统一异常处理
  // ------------------------------------------------------------------

  @Test
  @DisplayName("P7：生成全局异常处理器，把契约层异常映射为 HTTP 状态")
  void globalExceptionHandlerIsGenerated() throws IOException {
    new com.example.border.ontology.generator.action.ActionGenerator().generate(context());
    String handler = read("generated/com/example/border/app/action/GlobalExceptionHandler.java");

    assertThat(handler).contains("import org.springframework.web.bind.annotation.RestControllerAdvice;");
    assertThat(handler).contains("@RestControllerAdvice");
    // 六类契约层异常各有处理器。
    assertThat(handler).contains("@ExceptionHandler(ValidationException.class)");
    assertThat(handler).contains("@ExceptionHandler(NotFoundException.class)");
    assertThat(handler).contains("@ExceptionHandler(PreconditionException.class)");
    assertThat(handler).contains("@ExceptionHandler(AuthorizationException.class)");
    assertThat(handler).contains("@ExceptionHandler(IdempotencyException.class)");
    assertThat(handler).contains("@ExceptionHandler(MethodArgumentNotValidException.class)");
    // HTTP 状态映射。
    assertThat(handler).contains("HttpStatus.BAD_REQUEST");
    assertThat(handler).contains("HttpStatus.NOT_FOUND");
    assertThat(handler).contains("HttpStatus.UNPROCESSABLE_ENTITY");
    assertThat(handler).contains("HttpStatus.FORBIDDEN");
    assertThat(handler).contains("HttpStatus.CONFLICT");
  }

  @Test
  @DisplayName("P7：Action 控制器不再重复 try-catch 映射（改由全局处理器承担）")
  void actionControllerDoesNotDuplicateExceptionMapping() throws IOException {
    new com.example.border.ontology.generator.action.ActionGenerator().generate(context());
    String controller = read("generated/com/example/border/app/action/ActionController.java");

    // 全局处理器存在的前提下，控制器里的逐个 catch 就是重复映射 ——
    // 同一个错误码在不同入口会映射到不同状态。
    assertThat(controller).doesNotContain("catch (ValidationException");
    assertThat(controller).doesNotContain("catch (AuthorizationException");
    assertThat(controller).doesNotContain("catch (PreconditionException");
  }

  // ------------------------------------------------------------------
  // 直写权限：CRUD 写端点不得成为绕过 Action 的旁路
  // ------------------------------------------------------------------

  @Test
  @DisplayName("直写权限：生成物产出对象直写权限投影")
  void writePermissionProjectionIsGenerated() throws IOException {
    generate();
    String permissions = read("generated/com/example/border/app/support/ObjectWritePermissions.java");

    assertThat(permissions).contains("public final class ObjectWritePermissions");
    assertThat(permissions).contains("public static boolean canWrite(String role, String objectTypeId)");
    // 投影来自本体的 permissions.write —— 这里是 inspector 可直写查验任务。
    assertThat(permissions).contains("otp_inspection_task");
    assertThat(permissions).contains("inspector");
  }

  @Test
  @DisplayName("直写权限：有写权限的对象，其写端点校验 write 权限")
  void writableObjectWriteEndpointsCheckPermission() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/InspectionTaskController.java");

    // 写端点必须在动手之前校验权限 —— 否则 POST/PUT/DELETE 就是旁路。
    assertThat(controller).contains("@PostMapping");
    assertThat(controller).contains("@PutMapping");
    assertThat(controller).contains("@DeleteMapping");
    assertThat(controller).contains("checkWrite(role)");
    assertThat(controller).contains("ObjectWritePermissions.canWrite(role, \"otp_inspection_task\")");
    // 角色来自请求头，与 Action 通道同一套身份来源。
    assertThat(controller).contains("@RequestHeader(name = \"X-Role\"");
    // 无权时抛契约层异常，由全局处理器映射为 403。
    assertThat(controller).contains("throw new AuthorizationException(");
  }

  @Test
  @DisplayName("直写权限：无写权限的对象不生成写端点 —— 没有端点可绕")
  void nonWritableObjectHasNoWriteEndpoints() throws IOException {
    generate();
    String controller = read("generated/com/example/border/app/controller/ControlOrderController.java");

    // 布控指令的写权限为空 —— 它的状态只能经 Action 变更（那些动作是 R3）。
    assertThat(controller).doesNotContain("@PostMapping");
    assertThat(controller).doesNotContain("@PutMapping");
    assertThat(controller).doesNotContain("@DeleteMapping");
    // 读端点照常存在。
    assertThat(controller).contains("@GetMapping");
  }
}
