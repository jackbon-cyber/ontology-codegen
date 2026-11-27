package com.example.border.app.ontology;

import com.example.border.app.runtime.HotReloadException;
import com.example.border.app.runtime.OntologyHotReloadService;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.validator.ValidationError;
import com.example.border.ontology.validator.ValidationResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 本体工作台接口。
 *
 * <h2>它解决什么</h2>
 *
 * <p>本体是「业务语义的唯一真源」，但它此前只能用文本编辑器改 ——
 * 改完要跑构建才知道对不对。本接口把<b>本体本身</b>暴露出来：
 * 能浏览结构、能编辑、能<b>在保存前校验</b>（带精确到行的错误）。
 *
 * <h2>权限</h2>
 *
 * <p>本体是平台级资产 —— 改它等于改整个应用的行为。
 * 因此<b>读对所有人开放，写只有 {@code admin}</b>。
 * 这条规则不由本体声明（本体管的是业务对象的权限，不是平台自身的），
 * 所以在此处硬编码。
 */
@RestController
public class OntologyController {

  /** 唯一允许写本体的角色。 */
  private static final String ADMIN_ROLE = "admin";

  /** 单次批量提交允许的最大改动数 —— 防止一次请求把整个本体目录拖走。 */
  private static final int MAX_BATCH_SIZE = 200;

  private final OntologyWorkspace workspace;
  private final OntologyWorkbench workbench;
  private final OntologyGenerationService generation;
  private final OntologyHotReloadService hotReload;

  public OntologyController(
      OntologyWorkspace workspace,
      OntologyWorkbench workbench,
      OntologyGenerationService generation,
      OntologyHotReloadService hotReload) {
    this.workspace = workspace;
    this.workbench = workbench;
    this.generation = generation;
    this.hotReload = hotReload;
  }

  /**
   * 本体要素树。
   *
   * <p>左侧树的唯一数据源。返回按目录分组的文件清单 —— 每个文件就是本体的一个章节。
   *
   * @return 树结构
   */
  @GetMapping("/api/v1/ontology/tree")
  public ResponseEntity<Map<String, Object>> tree() {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("root", workspace.root().toString());
    response.put("exists", workspace.exists());

    List<Map<String, Object>> groups = new ArrayList<>();
    for (Map.Entry<String, List<String>> entry : workspace.groupByDirectory().entrySet()) {
      Map<String, Object> group = new LinkedHashMap<>();
      group.put("directory", entry.getKey());
      group.put("label", labelFor(entry.getKey()));
      group.put("editable", !isReference(entry.getKey()));
      group.put("files", entry.getValue());
      groups.add(group);
    }
    response.put("groups", groups);
    return ResponseEntity.ok(response);
  }

  /**
   * 读一个本体章节的原始 YAML。
   *
   * @param path 相对本体根的路径
   * @return 章节内容
   */
  @GetMapping("/api/v1/ontology/sections/{*path}")
  public ResponseEntity<Map<String, Object>> readSection(@PathVariable String path) {
    String relative = normalize(path);
    String content = workspace.read(relative);
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("path", relative);
    response.put("content", content);
    response.put("editable", !isReferencePath(relative));
    return ResponseEntity.ok(response);
  }

  /**
   * 保存一个本体章节。
   *
   * <p><b>保存前先校验</b>：把候选内容写到本体目录的临时副本上跑一遍完整校验，
   * 通过才落盘。校验不通过则<b>原文件不动</b>，并返回带行号的错误。
   *
   * @param path 相对本体根的路径
   * @param request 请求体 —— 含 {@code content} 与可选的 {@code expectedHash}
   * @param role 调用方角色
   * @return 保存结果
   */
  @PutMapping("/api/v1/ontology/sections/{*path}")
  public ResponseEntity<Map<String, Object>> saveSection(
      @PathVariable String path,
      @RequestBody SaveRequest request,
      @RequestHeader(name = "X-Role", required = false) String role) {
    if (!ADMIN_ROLE.equals(role)) {
      return failure(
          HttpStatus.FORBIDDEN,
          "PERMISSION_DENIED",
          "本体是平台级资产，只有 admin 能修改。当前角色: " + (role == null ? "未指定" : role));
    }
    String relative = normalize(path);
    if (isReferencePath(relative)) {
      return failure(
          HttpStatus.FORBIDDEN,
          "PERMISSION_DENIED",
          "冻结参考区是外部契约的快照，不可编辑 —— 改动它需要走评审流程。");
    }
    String content = request.content();
    if (content == null) {
      return failure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "内容不能为空");
    }

    // 并发保护：别人可能已经改过这个文件。
    if (request.expectedHash() != null && !request.expectedHash().isBlank()) {
      String current = workspace.read(relative);
      String currentHash = hash(current);
      if (!currentHash.equals(request.expectedHash())) {
        return failure(
            HttpStatus.CONFLICT,
            "CONFLICT",
            "文件已被其他人修改（当前内容与你打开时不一致），请重新加载后再改。");
      }
    }

    ValidationResult validation = workbench.validateCandidate(relative, content);
    if (!validation.isValid()) {
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("errorCode", "ONTOLOGY_INVALID");
      response.put("message", "校验未通过，原文件未改动");
      response.put("errors", renderErrors(validation.errors()));
      response.put("warnings", validation.warnings());
      return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(response);
    }

    workspace.write(relative, content);
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("path", relative);
    response.put("hash", hash(content));
    response.put("warnings", validation.warnings());
    response.put(
        "message",
        "已保存。点击「重载到运行时」即可生效 —— 无需重启服务。"
            + "若改动涉及对象类型的属性集合（新增字段），则需执行 mvn package 并重启。");
    return ResponseEntity.ok(response);
  }

  /**
   * <b>批量提交本体改动</b> —— 新增、修改、删除本体要素的正确入口。
   *
   * <h2>为什么必须有它</h2>
   *
   * <p>新增一个本体要素从来不是「加一个文件」这么单纯 —— 至少要同时改三处：
   * 新建要素文件、在 {@code ontology.yaml} 里声明它、在 {@code roles.yaml} 里给它执行权。
   * 而校验规则要求这三处<b>同时成立</b>。
   *
   * <p>于是单文件保存陷入<b>鸡生蛋死锁</b>：
   * 任何一次单独保存都会因「另外两处还没改」而校验失败 —— 而另外两处也各自失败。
   * 结果就是<b>三处都改不动</b>，界面无法新增任何本体要素。
   *
   * <p>批量提交把几处改动放进同一份临时副本里整体校验 ——
   * <b>要么一起通过并落盘，要么一起不通过</b>。
   *
   * @param request 请求体 —— 含改动清单
   * @param role 调用方角色
   * @return 提交结果
   */
  @PostMapping("/api/v1/ontology/changes")
  public ResponseEntity<Map<String, Object>> commitChanges(
      @RequestBody CommitRequest request,
      @RequestHeader(name = "X-Role", required = false) String role) {
    if (!ADMIN_ROLE.equals(role)) {
      return failure(
          HttpStatus.FORBIDDEN,
          "PERMISSION_DENIED",
          "本体是平台级资产，只有 admin 能修改。当前角色: " + (role == null ? "未指定" : role));
    }
    List<OntologyFileChange> changes = request.changes();
    if (changes == null || changes.isEmpty()) {
      return failure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "改动清单不能为空");
    }
    if (changes.size() > MAX_BATCH_SIZE) {
      return failure(
          HttpStatus.BAD_REQUEST,
          "INVALID_ARGUMENT",
          "单次最多提交 " + MAX_BATCH_SIZE + " 处改动，当前 " + changes.size() + " 处。");
    }

    // 冻结参考区只读 —— 与单文件保存保持同一条规则。
    for (OntologyFileChange change : changes) {
      String relative = normalize(change.path());
      if (isReferencePath(relative)) {
        return failure(
            HttpStatus.FORBIDDEN,
            "PERMISSION_DENIED",
            "冻结参考区是外部契约的快照，不可编辑：" + relative);
      }
    }

    ValidationResult validation = workbench.validateChanges(changes);
    if (!validation.isValid()) {
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("errorCode", "ONTOLOGY_INVALID");
      response.put("message", "校验未通过，所有文件均未改动");
      response.put("errors", renderErrors(validation.errors()));
      response.put("warnings", validation.warnings());
      return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(response);
    }

    // 先写内容、再删文件 —— 与校验时的顺序保持一致，避免同一批内互相干扰。
    Map<String, String> contents = new LinkedHashMap<>();
    List<String> deletions = new ArrayList<>();
    for (OntologyFileChange change : changes) {
      String relative = normalize(change.path());
      if (change.operationOrDefault() == OntologyFileChange.Operation.DELETE) {
        deletions.add(relative);
      } else {
        contents.put(relative, change.content() == null ? "" : change.content());
      }
    }
    if (!contents.isEmpty()) {
      workspace.writeAll(contents);
    }
    for (String relative : deletions) {
      workspace.delete(relative);
    }

    Map<String, Object> response = new LinkedHashMap<>();
    response.put("path", null);
    response.put("hash", hash(String.join("\n", contents.values())));
    response.put("warnings", validation.warnings());
    response.put("changedFiles", new ArrayList<>(contents.keySet()));
    response.put("deletedFiles", deletions);
    response.put(
        "message",
        "已提交 " + (contents.size() + deletions.size()) + " 处改动。"
            + "点击「重载到运行时」即可生效 —— 无需重启服务。");
    return ResponseEntity.ok(response);
  }

  /**
   * 冻结参考区（只读）。
   *
   * @return 参考文件清单与内容
   */
  @GetMapping("/api/v1/ontology/references")
  public ResponseEntity<Map<String, Object>> references() {
    Map<String, Object> response = new LinkedHashMap<>();
    List<Map<String, Object>> files = new ArrayList<>();
    for (String path : workspace.listReferenceFiles()) {
      Map<String, Object> file = new LinkedHashMap<>();
      file.put("path", path);
      file.put("content", workspace.read(path));
      files.add(file);
    }
    response.put("files", files);
    response.put("note", "冻结参考是外部契约的快照 —— 只读。改动它需要走评审流程。");
    return ResponseEntity.ok(response);
  }

  /**
   * 校验本体。
   *
   * @return 错误与提示（含行号）
   */
  @PostMapping("/api/v1/ontology/validate")
  public ResponseEntity<Map<String, Object>> validate() {
    ValidationResult result = workbench.validate();
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("valid", result.isValid());
    response.put("errors", renderErrors(result.errors()));
    response.put("warnings", result.warnings());
    return ResponseEntity.ok(response);
  }

  /**
   * 从本体生成代码。
   *
   * @param role 调用方角色
   * @return 生成的文件清单
   */
  @PostMapping("/api/v1/ontology/generate")
  public ResponseEntity<Map<String, Object>> generate(
      @RequestHeader(name = "X-Role", required = false) String role) {
    if (!ADMIN_ROLE.equals(role)) {
      return failure(
          HttpStatus.FORBIDDEN,
          "PERMISSION_DENIED",
          "只有 admin 能触发生成。当前角色: " + (role == null ? "未指定" : role));
    }
    OntologyGenerationService.GenerationResult result = generation.generate();
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("fileCount", result.fileCount());
    response.put("files", result.files());
    response.put("outputRoot", result.outputRoot());
    response.put(
        "message",
        "已生成 " + result.fileCount() + " 个文件。生成的代码需执行 mvn package 并重启服务才会生效。");
    return ResponseEntity.ok(response);
  }

  /**
   * <b>重新加载本体到运行时。</b>
   *
   * <p>这是「改本体不用重启」的那一步。改完 YAML 点一下这里，
   * 运行时立刻按新规则跑 —— 不用 {@code mvn package}，不用重启服务。
   *
   * <p><b>失败时不影响正在跑的动作</b>：校验不过就不换版，旧版本继续服务。
   * 返回体里会说清楚「哪些改动没生效、为什么」。
   *
   * @param role 调用方角色
   * @return 重载结果 —— 变了什么、哪些需要重新构建
   */
  @PostMapping("/api/v1/ontology/reload")
  public ResponseEntity<Map<String, Object>> reload(
      @RequestHeader(name = "X-Role", required = false) String role) {
    if (!ADMIN_ROLE.equals(role)) {
      return failure(
          HttpStatus.FORBIDDEN,
          "PERMISSION_DENIED",
          "本体是平台级资产，只有 admin 能触发重载。当前角色: " + (role == null ? "未指定" : role));
    }
    try {
      OntologyHotReloadService.ReloadOutcome outcome = hotReload.reload(false);
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("ok", true);
      response.put("version", outcome.reload().loadedAt());
      response.put(
          "message",
          "已重新加载。运行中的动作现在按新本体执行 —— 无需重启服务。");
      response.put("changedActions", outcome.reload().changedActions());
      response.put("addedActions", outcome.reload().addedActions());
      response.put("removedActions", outcome.reload().removedActions());
      response.put("changedObjectTypes", outcome.reload().changedObjectTypes());
      response.put("actionCount", outcome.reload().actionIds().size());
      response.put("hasChanges", outcome.report().hasAnyChange());
      response.put("warnings", outcome.warnings());
      return ResponseEntity.ok(response);
    } catch (HotReloadException e) {
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("ok", false);
      response.put("errorCode", "HOT_RELOAD_REJECTED");
      response.put("message", e.getMessage());
      response.put("versionChanged", e.versionChanged());
      response.put("errors", renderErrors(e.errors()));
      response.put("warnings", e.warnings());
      return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(response);
    }
  }

  /**
   * 运行时当前生效的本体状态 —— 界面显示「现在跑的是哪一版」。
   *
   * @return 状态
   */
  @GetMapping("/api/v1/ontology/runtime-status")
  public ResponseEntity<Map<String, Object>> runtimeStatus() {
    OntologyHotReloadService.CurrentStatus status = hotReload.status();
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("version", status.version());
    response.put("loadedAt", status.loadedAt());
    response.put("declaredActions", status.declaredActions());
    response.put("declaredObjectTypes", status.declaredObjectTypes());
    response.put("interpretedActions", status.interpretedActions());
    // 对象类型的属性清单 —— 新建要素时按它生成合法的副作用声明。
    // 不给这份元数据的话，前端只能写死字段名，换个目标对象就必然校验失败。
    response.put("objectTypes", status.objectTypes());
    response.put(
        "message",
        "运行时已加载本体版本 " + status.version() + "，解释器接管 " + status.interpretedActions().size() + " 个动作。");
    return ResponseEntity.ok(response);
  }

  /**
   * 本体概览 —— 界面上方的计数条。
   *
   * @return 要素计数
   */
  @GetMapping("/api/v1/ontology/overview")
  public ResponseEntity<Map<String, Object>> overview() {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("root", workspace.root().toString());
    response.put("exists", workspace.exists());
    if (!workspace.exists()) {
      response.put("message", "本体目录不存在：" + workspace.root());
      return ResponseEntity.ok(response);
    }
    try {
      Ontology ontology = workbench.load();
      response.put("version", ontology.version());
      response.put("domain", ontology.domain());
      response.put("objectTypeCount", ontology.objectTypes().size());
      response.put("actionTypeCount", ontology.actionTypes().size());
      response.put("linkTypeCount", ontology.linkTypes().size());
      response.put("functionCount", ontology.functions().size());
      response.put("roleCount", ontology.roles().size());
      return ResponseEntity.ok(response);
    } catch (OntologyLoadException e) {
      response.put("message", e.getMessage());
      response.put("loadable", false);
      return ResponseEntity.ok(response);
    }
  }

  // ------------------------------------------------------------------
  // 内部
  // ------------------------------------------------------------------

  /** 去掉 URL 里的前导斜杠（Spring 的 {@code {*path}} 会带上）。 */
  private String normalize(String path) {
    String cleaned = path == null ? "" : path.trim();
    while (cleaned.startsWith("/")) {
      cleaned = cleaned.substring(1);
    }
    return cleaned;
  }

  /** 该路径是否在冻结参考区。 */
  private boolean isReferencePath(String path) {
    return path.startsWith("_reference/");
  }

  /** 该目录是否是冻结参考区。 */
  private boolean isReference(String directory) {
    return "_reference".equals(directory);
  }

  /** 目录名 → 中文标签。 */
  private String labelFor(String directory) {
    return switch (directory) {
      case "" -> "入口";
      case "object-types" -> "对象类型";
      case "link-types" -> "关系类型";
      case "action-types" -> "动作类型";
      case "functions" -> "函数";
      case "properties" -> "共享属性";
      case "_reference" -> "冻结参考";
      default -> directory;
    };
  }

  /** 渲染错误列表。 */
  private List<Map<String, Object>> renderErrors(List<ValidationError> errors) {
    List<Map<String, Object>> rendered = new ArrayList<>();
    for (ValidationError error : errors) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("itemId", error.itemId());
      item.put("file", error.file());
      item.put("line", error.line());
      item.put("hasLine", error.hasLine());
      item.put("reason", error.reason());
      item.put("suggestion", error.suggestion());
      rendered.add(item);
    }
    return rendered;
  }

  /** 内容哈希（SHA-256 前 16 位，够用且短）。 */
  private String hash(String content) {
    try {
      java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
      byte[] bytes = digest.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(bytes).substring(0, 16);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  /** 统一失败响应体。 */
  private ResponseEntity<Map<String, Object>> failure(
      HttpStatus status, String errorCode, String message) {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("errorCode", errorCode);
    response.put("message", message);
    return ResponseEntity.status(status).body(response);
  }

  /**
   * 保存请求体。
   *
   * @param content 新的 YAML 内容
   * @param expectedHash 打开时读到的内容哈希 —— 用于并发检测
   */
  public record SaveRequest(String content, String expectedHash) {}

  /**
   * 批量提交请求体。
   *
   * @param changes 改动清单
   */
  public record CommitRequest(List<OntologyFileChange> changes) {}
}
