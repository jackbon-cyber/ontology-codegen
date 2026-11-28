package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端到端：打包产物<b>真的能启动</b>，且启动后能经 HTTP 走通业务链路。
 *
 * <h2>为什么必须单独存在</h2>
 *
 * <p>其它契约测试都跑在 <b>Spring 上下文里</b>（{@code @SpringBootTest}）——
 * 它们验证的是「应用内部逻辑对不对」。但有一类失败它们<b>结构性地测不到</b>：
 * <b>打包配置层面的失败</b>。
 *
 * <p>典型例子：{@code mvn package} 产出的 jar 没有主清单（缺 {@code spring-boot-maven-plugin} 的
 * repackage 目标），{@code java -jar} 直接报「中没有主清单属性」。
 * 应用<b>测试全绿</b> —— 因为测试根本没用那个 jar；
 * 而交付出去的东西<b>根本跑不起来</b>。
 *
 * <p>OpenSpec §5.4 要求「生成物可编译可启动，启动后数据库含种子数据且可经接口读取」，
 * 这条要求只能由本测试守住。
 *
 * <h2>为什么用 failsafe 而不是 surefire</h2>
 *
 * <p>本测试需要 <b>先打包、再启动 jar</b> —— 顺序不能反。
 * surefire 跑在 {@code test} 阶段，那时 jar 还不存在。
 * failsafe 跑在 {@code integration-test} 阶段，jar 已由 {@code package} 产出。
 *
 * <h2>为什么用真实的子进程</h2>
 *
 * <p>不用 {@code SpringApplication.run} 起一个内嵌实例 ——
 * 那样测的是「classpath 上的类能否启动」，<b>不是</b>「打出来的 jar 能否启动」。
 * 前者通过、后者失败的情况真实存在（本项目就发生过）。
 */
class PackagedJarStartupIT {

  /** 启动用的端口 —— 避开常用端口，减少与本机其它服务的冲突。 */
  private static final int PORT = 18099;

  /** 启动进程的存活标记。 */
  private static Process process;

  /**
   * 应用只启动<b>一次</b>，整个测试类共享。
   *
   * <p><b>为什么不用 {@code @BeforeEach}</b>：早先这里是 {@code @BeforeEach}，
   * 于是 7 个测试方法把应用<b>起了 7 次</b>。而本机启动一次要 50 多秒
   * （4 核机器上 Hibernate 初始化就是大头），于是整类跑下来 7 分钟起步，
   * 而且每次启动都在跟 120 秒的等待上限赛跑 ——
   * 机器稍微忙一点，就有测试在「应用还没起来」上超时失败。
   *
   * <p>实测：这样的超时失败是<b>随机的</b> —— 同一个提交，一次跑挂 2 个，
   * 下一次跑挂 1 个，再下一次全绿。绿色的 CI 靠运气，这不是能接受的测试。
   *
   * <p>共享一个实例之所以安全：这些用例查的是<b>不同的东西</b> ——
   * 界面能不能打开、种子数据在不在、Action 链路通不通、权限闸门挡不挡。
   * 唯一会互相干扰的是「状态」：{@code actionExecutesOverHttp} 建的
   * {@code TASK-IT-001} 和 {@code crudWriteIsGuardedOverHttp} 建的
   * {@code TASK-IT-WRITE} 是不同的 task_code，互不覆盖；
   * 而幂等键也都带了各自的前缀。所以同一条库里跑不会串。
   *
   * <p>真正需要「每次都干净」的用例，应该去 {@code @SpringBootTest} 里测
   * （每次一个全新上下文），而不是靠重启 jar。
   */
  @BeforeAll
  static void startApplicationOnce() throws Exception {
    Path jar = packagedJar();
    assertThat(jar)
        .as("打包产物应存在 —— 先跑 mvn package（或 mvn verify）")
        .exists();

    List<String> command = new ArrayList<>();
    command.add(javaBinary());
    command.add("-jar");
    command.add(jar.toAbsolutePath().toString());
    command.add("--server.port=" + PORT);

    ProcessBuilder builder = new ProcessBuilder(command);
    builder.redirectErrorStream(true);
    builder.redirectOutput(newProcessLog().toFile());
    process = builder.start();

    assertThat(waitForStartup())
        .as("应用应在 180 秒内启动完成")
        .isTrue();
  }

  @AfterAll
  static void stopApplicationOnce() throws Exception {
    if (process == null) {
      return;
    }
    // 先礼后兵，但<b>最终必须强杀</b>。
    //
    // <p>只调 destroy() 在 Windows 上不够：它发的是 SIGTERM，Spring Boot 不监听它，
    // 进程会活下来 —— 表现为 jar 文件被占用，下一次 mvn clean 直接失败，
    // 而失败点在 clean 阶段，与真正的原因（测试没关进程）隔了三层日志。
    // 曾经就这么被误导过一次。
    //
    // <p>所以：destroy → 等 15 秒 → 不行就 destroyForcibly → 再等 → 还不死就
    // destroyForcibly 的子孙进程（Spring Boot 可能 fork 过）。
    process.destroy();
    if (!process.waitFor(15, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      process.waitFor(15, TimeUnit.SECONDS);
    }
    if (process.isAlive()) {
      // 最后手段：按命令行特征找子孙进程并强杀。
      ProcessHandle.of(process.pid())
          .ifPresent(
              handle ->
                  handle
                      .descendants()
                      .forEach(
                          child -> {
                            child.destroyForcibly();
                            child.onExit();
                          }));
      process.destroyForcibly();
      process.waitFor(10, TimeUnit.SECONDS);
    }
  }

  @Test
  @DisplayName("打出来的 jar 能启动 —— 缺主清单这类打包缺陷在这里被拦住")
  void jarStartsSuccessfully() {
    assertThat(process.isAlive()).as("应用进程应存活").isTrue();
  }

  @Test
  @DisplayName("打包产物里带着界面 —— 根路径直接是值班台，不是 404")
  void packagedJarServesTheConsoleUi() throws Exception {
    // <b>为什么这条要单独守</b>：界面是前端构建产物，靠 Maven 生命周期打进 jar。
    // 一旦那条链路断了（npm 装不上、构建被跳过、静态目录被清掉），
    // 后端<b>照常工作</b> —— 所有接口测试全绿，jar 也能启动 ——
    // 但交付出去的东西没有界面。
    //
    // 这种缺陷只在演示现场暴露，代价最高。测试里必须守住。
    String root = get("/");
    assertThat(root)
        .as("根路径应返回值班台页面")
        .contains("<div id=\"app\">")
        .contains("边检值班台");

    // 页面引用的静态资源必须真的在 jar 里 —— index.html 存在但 assets 404 更隐蔽。
    String html = get("/");
    String asset = java.util.regex.Pattern.compile("src=\"(/assets/[^\"]+)\"")
        .matcher(html)
        .results()
        .findFirst()
        .map(m -> m.group(1))
        .orElseThrow(() -> new AssertionError("页面应引用构建产出的 JS 资源"));
    assertThat(get(asset)).as("静态资源 %s 应可访问", asset).isNotEmpty();
  }

  @Test
  @DisplayName("启动后种子数据可经 HTTP 接口读出 —— 演示链路的第一段不是空的")
  void seedDataIsReadableOverHttp() throws Exception {
    String body = get("/api/v1/otp-vessel");
    assertThat(body).as("接口应返回种子里的两条船").contains("413567890").contains("412345678");
  }

  @Test
  @DisplayName("经 HTTP 走通一条 Action 链路 —— 参数、状态、事件都对")
  void actionExecutesOverHttp() throws Exception {
    // 创建查验任务。
    String created =
        post(
            "/api/v1/actions/createInspectionTask",
            "{\"task_code\":\"TASK-IT-001\",\"order_code\":\"ORD-2026-001\"}",
            "duty_officer",
            "it-create-1");
    assertThat(created).as("创建任务应产出 otp.task.created").contains("otp.task.created");

    // 指派给核查员。
    String assigned =
        post(
            "/api/v1/actions/assignInspectionTask",
            "{\"task_code\":\"TASK-IT-001\",\"assignee_id\":\"P001\"}",
            "duty_officer",
            "it-assign-1");
    assertThat(assigned).as("指派后状态应为 IN_PROGRESS").contains("IN_PROGRESS");

    // 提交命中结论。
    String hit =
        post(
            "/api/v1/actions/submitInspectionResult",
            "{\"task_code\":\"TASK-IT-001\",\"result\":\"HIT\",\"conclusion\":\"found contraband\","
                + "\"evidence_refs\":\"EV-IT-001\"}",
            "inspector",
            "it-result-1");
    assertThat(hit)
        .as("HIT 分支应产出两个事件")
        .contains("otp.task.completed")
        .contains("disposal.task.created");
    assertThat(hit).as("任务应转为 DONE").contains("\"status\":\"DONE\"");
  }

  @Test
  @DisplayName("R3 动作经 HTTP 直调被拒 —— 闸门在真实链路上也生效")
  void r3DirectCallIsRejectedOverHttp() throws Exception {
    int status =
        postForStatus(
            "/api/v1/actions/closeControlOrder",
            "{\"order_code\":\"ORD-2026-001\",\"reason\":\"direct\"}",
            "commander",
            "it-r3-1");
    assertThat(status).as("R3 直调应返回 403").isEqualTo(403);
  }

  @Test
  @DisplayName("CRUD 写端点经 HTTP 也要过权限 —— 旁路在真实链路上同样被关着")
  void crudWriteIsGuardedOverHttp() throws Exception {
    String json =
        "{\"taskCode\":\"TASK-IT-WRITE\",\"taskType\":\"INSPECTION\",\"status\":\"PENDING\","
            + "\"tenantId\":\"default\",\"sourceSystem\":\"BORDER\","
            + "\"sourceRecordId\":\"SRC-IT-WRITE\",\"objectVersion\":1}";

    // 无 write 权限的角色 → 403。
    assertThat(postForStatus("/api/v1/otp-inspection-task", json, "commander", "it-write-1"))
        .as("无写权限的角色直写应被拒").isEqualTo(403);

    // 无角色请求头 → 403（缺身份不等于有权限）。
    assertThat(postWithoutRoleForStatus("/api/v1/otp-inspection-task", json))
        .as("缺角色的直写应被拒").isEqualTo(403);

    // 持有 write 权限的角色 → 201。
    assertThat(postForStatus("/api/v1/otp-inspection-task", json, "inspector", "it-write-2"))
        .as("有写权限的角色直写应成功").isEqualTo(201);
  }

  @Test
  @DisplayName("无写权限的对象经 HTTP 没有写端点 —— 没有端点可绕")
  void nonWritableObjectHasNoWriteEndpointOverHttp() throws Exception {
    String json =
        "{\"orderCode\":\"ORD-IT-WRITE\",\"vesselId\":\"V-IT\",\"controlType\":\"FUZAN\","
            + "\"status\":\"ACTIVE\",\"effectiveFrom\":\"2026-11-01T00:00:00\","
            + "\"tenantId\":\"default\",\"sourceSystem\":\"BORDER\","
            + "\"sourceRecordId\":\"SRC-IT-ORD\",\"objectVersion\":1}";

    assertThat(postForStatus("/api/v1/otp-control-order", json, "admin", "it-ord-1"))
        .as("布控指令不应有直写端点")
        .isIn(404, 405);
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 找出打包产物。 */
  private static Path packagedJar() throws Exception {
    Path target = Path.of("target").toAbsolutePath();
    assertThat(target).as("应在 generated-app 模块目录下运行").exists();
    try (var files = Files.list(target)) {
      List<Path> jars =
          files
              .filter(p -> p.getFileName().toString().endsWith(".jar"))
              .filter(p -> !p.getFileName().toString().endsWith(".jar.original"))
              .toList();
      assertThat(jars).as("target 下应有打包出的 jar").hasSize(1);
      return jars.get(0);
    }
  }

  /**
   * 当前 JVM 用的 java 可执行文件。
   *
   * <p>不写死 {@code java.exe} —— Windows 上带 {@code .exe} 后缀，Linux 上没有。
   * CI 跑在 ubuntu 上，写死 {@code .exe} 会让这个用例在 CI 上必然失败。
   */
  private static String javaBinary() {
    Path javaHome = Path.of(System.getProperty("java.home"));
    Path windows = javaHome.resolve("bin").resolve("java.exe");
    return Files.exists(windows) ? windows.toString()
                                 : javaHome.resolve("bin").resolve("java").toString();
  }

  /** 子进程的日志文件。 */
  private static Path newProcessLog() {
    try {
      return Files.createTempFile("generated-app-it-", ".log");
    } catch (Exception e) {
      throw new IllegalStateException("创建进程日志文件失败", e);
    }
  }

  /** 等待应用启动完成（轮询健康端点）。 */
  private static boolean waitForStartup() {
    // 上限 180 秒 —— 本机实测启动要 50~60 秒（4 核机器 + Hibernate 初始化），
    // 机器繁忙时会更久。120 秒太紧，繁忙时会在「应用还没起来」上误判失败。
    long deadline = System.currentTimeMillis() + 180_000L;
    while (System.currentTimeMillis() < deadline) {
      if (process != null && !process.isAlive()) {
        return false;
      }
      try {
        HttpURLConnection connection = open("/api/v1/otp-vessel");
        if (connection.getResponseCode() == 200) {
          return true;
        }
      } catch (Exception ignored) {
        // 还没起来 —— 继续等。
      }
      try {
        Thread.sleep(1000L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return false;
  }

  /** GET 请求并返回响应体。 */
  private static String get(String path) throws Exception {
    HttpURLConnection connection = open(path);
    assertThat(connection.getResponseCode()).as("GET %s 应返回 200", path).isEqualTo(200);
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
      StringBuilder sb = new StringBuilder();
      String line;
      while ((line = reader.readLine()) != null) {
        sb.append(line);
      }
      return sb.toString();
    }
  }

  /** POST 请求并返回响应体。 */
  private static String post(String path, String json, String role, String idempotencyKey)
      throws Exception {
    HttpURLConnection connection = open(path);
    connection.setRequestMethod("POST");
    connection.setDoOutput(true);
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
    connection.setRequestProperty("X-Role", role);
    connection.setRequestProperty("Idempotency-Key", idempotencyKey);
    try (var out = connection.getOutputStream()) {
      out.write(json.getBytes(StandardCharsets.UTF_8));
    }
    int status = connection.getResponseCode();
    String body = readBody(connection, status);
    assertThat(status).as("POST %s 应返回 200，实际 %d：%s", path, status, body).isEqualTo(200);
    return body;
  }

  /** POST 请求并返回状态码（用于断言失败场景）。 */
  private int postForStatus(String path, String json, String role, String idempotencyKey)
      throws Exception {
    HttpURLConnection connection = open(path);
    connection.setRequestMethod("POST");
    connection.setDoOutput(true);
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
    connection.setRequestProperty("X-Role", role);
    connection.setRequestProperty("Idempotency-Key", idempotencyKey);
    try (var out = connection.getOutputStream()) {
      out.write(json.getBytes(StandardCharsets.UTF_8));
    }
    int status = connection.getResponseCode();
    readBody(connection, status);
    return status;
  }

  /** POST 请求但不带角色头 —— 用于断言「缺身份不等于有权限」。 */
  private int postWithoutRoleForStatus(String path, String json) throws Exception {
    HttpURLConnection connection = open(path);
    connection.setRequestMethod("POST");
    connection.setDoOutput(true);
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
    try (var out = connection.getOutputStream()) {
      out.write(json.getBytes(StandardCharsets.UTF_8));
    }
    int status = connection.getResponseCode();
    readBody(connection, status);
    return status;
  }

  /** 打开连接（超时设短，避免启动阶段长时间挂住）。 */
  private static HttpURLConnection open(String path) throws Exception {
    HttpURLConnection connection =
        (HttpURLConnection) URI.create("http://localhost:" + PORT + path).toURL().openConnection();
    connection.setConnectTimeout(2000);
    connection.setReadTimeout(10000);
    return connection;
  }

  /** 读响应体（成功读 inputStream，失败读 errorStream）。 */
  private static String readBody(HttpURLConnection connection, int status) {
    try (var stream =
        status >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
      if (stream == null) {
        return "";
      }
      try (BufferedReader reader =
          new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
          sb.append(line);
        }
        return sb.toString();
      }
    } catch (Exception e) {
      return "";
    }
  }
}
