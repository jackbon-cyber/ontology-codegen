package com.example.border.ontology.validator;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 真实本体上的分支级行号定位验收。
 *
 * <p><b>为什么 fixture 用例不够</b>：{@code ReferenceConsistencyValidatorTest} 里
 * 已有「MISS 分支的行号指向 MISS 而不是 HIT」的用例，但那是<b>手工造的 fixture</b> ——
 * 分支数、事件名、行号都是为测试量身定做的。fixture 通过，只能证明
 * 「定位机制在这个 fixture 上是对的」；它<b>证明不了</b>真实本体上的行号是对的。
 *
 * <p><b>真实本体的特殊性</b>：{@code submitInspectionResult} 的 HIT 与 MISS
 * 两个分支<b>产出完全相同的事件类型</b> {@code otp.task.completed}
 * （设计文档 §5.6 的两处）。这是「按 Action 作用域定位」必然出错的场景 ——
 * 它会命中第一个（HIT）分支的行号，给出一个「精确但错误」的位置。
 * spec 明令禁止这种行号，因此必须在<b>真实本体</b>上验它。
 *
 * <p><b>判据的设计要点</b>：两个分支的事件类型必须改成<b>同一个</b>未登记的类型。
 * 若只改一个分支，改后的类型名在整个 Action 作用域里是<b>唯一</b>的 ——
 * 即使用「按 Action 作用域定位」也能碰巧找到正确行号，测试就<b>区分不出</b>
 * 定位是否真的按分支下标圈定。改成同一个类型后：
 * 按 Action 作用域定位 → 两个错误都落在 55 行（第一个分支）；
 * 按分支下标定位 → 两个错误分别落在 55 与 64 行。
 * 两种实现的差别因此<b>可观测</b>。
 */
class RealOntologyBranchLineNumberTest {

  /** 真实本体目录 —— 相对本模块（{@code ontology-core}）的上一级。 */
  private static final Path REAL_ONTOLOGY = Path.of("..", "ontology").toAbsolutePath().normalize();

  /** 被改动的动作文件（相对本体根）。 */
  private static final String ACTION_FILE = "action-types/submit-inspection-result.yaml";

  /** 替换用的未登记事件类型。 */
  private static final String UNREGISTERED = "border.unregistered.event";

  /** 被替换的事件类型 —— HIT 与 MISS 两个分支产出的是<b>同一个</b>类型。 */
  private static final String SHARED_EVENT = "otp.task.completed";

  @Test
  @DisplayName("真实本体上，两个分支产出同名未登记事件时，行号分别指向各自的分支")
  void bothBranchErrorsPointToTheirOwnBranch() throws IOException {
    Path dir = copyRealOntology();
    Path actionFile = dir.resolve(ACTION_FILE);

    List<String> lines = Files.readAllLines(actionFile, StandardCharsets.UTF_8);
    int hitEventLine = eventLine(lines, 0);
    int missEventLine = eventLine(lines, 1);

    // 两个分支改成<b>同一个</b>未登记类型 —— 这是让「定位是否按分支圈定」可观测的关键。
    lines.set(hitEventLine - 1, lines.get(hitEventLine - 1).replace(SHARED_EVENT, UNREGISTERED));
    lines.set(missEventLine - 1, lines.get(missEventLine - 1).replace(SHARED_EVENT, UNREGISTERED));
    Files.write(actionFile, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));

    Ontology ontology = new OntologyLoader().load(dir);
    ValidationResult result = new ReferenceConsistencyValidator().validate(ontology, dir);

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "submitInspectionResult".equals(e.itemId())).toList();

    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(2);
    assertThat(matched).allSatisfy(e -> assertThat(e.reason()).contains(UNREGISTERED));

    // 两个错误必须落在<b>各自</b>的分支上。
    // 若两个都落在同一行，说明定位退化成了「按 Action 作用域取第一个」——
    // 那是「精确但错误」的位置（MISS 分支的错误被指到了 HIT 分支）。
    assertThat(matched)
        .extracting(ValidationError::line)
        .as(
            "两个分支的错误必须分别落在第 %d 行与第 %d 行 —— 都落在同一行说明定位没按分支圈定",
            hitEventLine, missEventLine)
        .containsExactlyInAnyOrder(hitEventLine, missEventLine);
  }

  @Test
  @DisplayName("真实本体上，只有 MISS 分支出错时，行号指向 MISS 分支而不是 HIT 分支")
  void missBranchErrorPointsToMissBranch() throws IOException {
    Path dir = copyRealOntology();
    Path actionFile = dir.resolve(ACTION_FILE);

    List<String> lines = Files.readAllLines(actionFile, StandardCharsets.UTF_8);
    int hitEventLine = eventLine(lines, 0);
    int missEventLine = eventLine(lines, 1);

    String missLine = lines.get(missEventLine - 1);
    lines.set(missEventLine - 1, missLine.replace(SHARED_EVENT, UNREGISTERED));
    Files.write(actionFile, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));

    Ontology ontology = new OntologyLoader().load(dir);
    ValidationResult result = new ReferenceConsistencyValidator().validate(ontology, dir);

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "submitInspectionResult".equals(e.itemId())).toList();

    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(1);
    ValidationError error = matched.get(0);
    assertThat(error.reason()).contains(UNREGISTERED);
    assertThat(error.line())
        .as(
            "行号必须落在 MISS 分支（第 %d 行），不能落到 HIT 分支（第 %d 行）—— "
                + "落到 HIT 分支就是「精确但错误」的位置",
            missEventLine, hitEventLine)
        .isEqualTo(missEventLine);
  }

  @Test
  @DisplayName("真实本体上，只有 HIT 分支出错时，行号指向 HIT 分支 —— 两个分支能各自定位")
  void hitBranchErrorPointsToHitBranch() throws IOException {
    Path dir = copyRealOntology();
    Path actionFile = dir.resolve(ACTION_FILE);

    List<String> lines = Files.readAllLines(actionFile, StandardCharsets.UTF_8);
    int hitEventLine = eventLine(lines, 0);

    String hitLine = lines.get(hitEventLine - 1);
    lines.set(hitEventLine - 1, hitLine.replace(SHARED_EVENT, UNREGISTERED));
    Files.write(actionFile, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));

    Ontology ontology = new OntologyLoader().load(dir);
    ValidationResult result = new ReferenceConsistencyValidator().validate(ontology, dir);

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "submitInspectionResult".equals(e.itemId())).toList();

    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(1);
    assertThat(matched.get(0).line())
        .as("行号必须落在 HIT 分支（第 %d 行）", hitEventLine)
        .isEqualTo(hitEventLine);
  }

  /**
   * 定位共享事件类型所在的行（1 起始）。
   *
   * <p><b>为什么按内容定位而不是写死行号</b>：写死的行号会随本体任何一次编辑而失效 ——
   * 本体加一行参数说明，测试就红了，而红的理由（行号漂了）与它真正要验的
   * 「行号定位是否按分支圈定」毫无关系。测试失败应当指向被验的性质，
   * 不是指向本体的排版。
   *
   * <p>本文件里 HIT 分支在 MISS 分支<b>之前</b>，故按出现次序取第 {@code occurrence} 个。
   *
   * @param lines 动作文件的所有行
   * @param occurrence 第几个出现（0 起始）
   * @return 该事件声明所在行（1 起始）
   */
  private static int eventLine(List<String> lines, int occurrence) {
    List<Integer> matches = new java.util.ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).contains(SHARED_EVENT)) {
        matches.add(i + 1);
      }
    }
    assertThat(matches)
        .as("真实本体里应有 2 处 %s 声明（HIT 与 MISS 各一处），实际 %s", SHARED_EVENT, matches)
        .hasSize(2);
    assertThat(matches.get(0)).as("两个分支的事件声明应不在同一行").isNotEqualTo(matches.get(1));
    return matches.get(occurrence);
  }

  /**
   * 复制真实本体到临时目录。
   *
   * <p><b>为什么复制而不是就地改</b>：真实本体是仓库里的交付物，测试不该有副作用 ——
   * 就地改会在测试失败时留下一个被污染的本体。
   */
  private Path copyRealOntology() throws IOException {
    assertThat(Files.isDirectory(REAL_ONTOLOGY))
        .as("真实本体目录应存在于 %s", REAL_ONTOLOGY)
        .isTrue();

    Path target = Files.createTempDirectory("real-ontology-");
    try (Stream<Path> paths = Files.walk(REAL_ONTOLOGY)) {
      for (Path source : paths.toList()) {
        Path destination = target.resolve(REAL_ONTOLOGY.relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(destination);
        } else {
          Files.createDirectories(destination.getParent());
          Files.copy(source, destination);
        }
      }
    }
    return target;
  }
}
