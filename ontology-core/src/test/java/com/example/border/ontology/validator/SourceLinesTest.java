package com.example.border.ontology.validator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 源 YAML 行号定位器的验证测试。
 *
 * <p>聚焦三件容易出错的事：
 *
 * <ol>
 *   <li>属性名写在 flow-mapping 的<b>值</b>位置时（{@code - {name: status, ...}}）也能定位；
 *   <li>作用域找不到而回退到整份文档时，<b>命中多个候选就放弃定位</b> ——
 *       取第一个会得到一个「精确但错误」的行号，比诚实的哨兵 0 更有害；
 *   <li>定位不到时返回空，而不是 0 或某个猜测值。
 * </ol>
 */
class SourceLinesTest {

  @Test
  @DisplayName("KEY_OR_VALUE 能命中 flow-mapping 值位置上的属性名")
  void locatesPropertyNameInFlowMappingValuePosition() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_vessel
                properties:
                  - {name: vessel_id, type: string}
                  - {name: status, type: string}
                """));

    OptionalInt located = lines.locate("otp_vessel", SourceLines.Anchor.keyOrValue("status"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(4);
  }

  @Test
  @DisplayName("KEY_OR_VALUE 命中键位置时同样能定位")
  void locatesKeyPosition() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_vessel
                properties:
                  - name: status
                    type: string
                """));

    OptionalInt located = lines.locate("otp_vessel", SourceLines.Anchor.keyOrValue("status"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(3);
  }

  @Test
  @DisplayName("KEY_OR_VALUE 优先取「显式名字声明」（name: status）而不是更早的普通取值行")
  void keyOrValuePrefersExplicitNameDeclaration() throws IOException {
    // 「status」在第 8 行作为 lifecycle.stateField 的<b>取值</b>出现（第 3 行还出现在一个更早的普通取值上），
    // 而真正把它<b>当作名字写下来</b>的是第 10 行的 `- {name: status, ...}`。
    // 名字声明的语义相关性最强，因此必须优先于更早的普通取值行。
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_vessel
                domain: d
                kind: status
                lifecycle:
                  stateField: status
                  initial: ACTIVE
                properties:
                  - {name: vessel_id, type: string}
                  - {name: status, type: string}
                """));

    OptionalInt located = lines.locate("otp_vessel", SourceLines.Anchor.keyOrValue("status"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(9);
  }

  @Test
  @DisplayName("KEY_OR_VALUE 在没有名字声明时回落到键位置命中")
  void keyOrValueFallsBackToKeyPosition() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_vessel
                status:
                  kind: string
                """));

    OptionalInt located = lines.locate("otp_vessel", SourceLines.Anchor.keyOrValue("status"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(2);
  }

  @Test
  @DisplayName("作用域找不到且锚点在整份文档里唯一时，仍能定位")
  void locatesWhenScopeFallsBackToDocumentWithUniqueCandidate() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_other
                target: otp_not_exists
                """));

    OptionalInt located = lines.locate("no-such-id", SourceLines.Anchor.keyAndValue("target", "otp_not_exists"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(2);
  }

  @Test
  @DisplayName("作用域找不到且锚点命中多个候选时放弃定位，不给「精确但错误」的行号")
  void abandonsLocationWhenFallbackHasMultipleCandidates() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                definitions:
                  - id: otp_a
                    target: otp_not_exists
                  - id: otp_b
                    target: otp_not_exists
                """));

    OptionalInt located = lines.locate("no-such-id", SourceLines.Anchor.keyAndValue("target", "otp_not_exists"));

    assertThat(located).isEmpty();
  }

  @Test
  @DisplayName("定位不到时返回空，由调用方降级为哨兵行号")
  void returnsEmptyWhenAnchorAbsent() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_vessel
                name: vessel
                """));

    assertThat(lines.locate("otp_vessel", SourceLines.Anchor.keyOnly("status"))).isEmpty();
  }

  @Test
  @DisplayName("VALUE_ONLY_UNIQUE 在取值出现多次时放弃定位，不取第一个冒充精确位置")
  void valueOnlyUniqueAbandonsLocationWhenMultipleMatches() throws IOException {
    // 「MISS」既出现在属性枚举里，也出现在 effects.set 的 const 里 ——
    // 取第一个会得到一个「精确但错误」的行号。
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                request:
                  properties:
                    - {name: result, type: string, enum: [HIT, MISS]}
                effects:
                  update:
                    object: otp_vessel
                    set:
                      result: {const: MISS}
                """));

    assertThat(lines.locate("submitResult", SourceLines.Anchor.valueOnlyUnique("MISS"))).isEmpty();
    // VALUE_ONLY（非唯一）仍取第一个 —— 它用于「取值本身就是语义位置」的锚点。
    assertThat(lines.locate("submitResult", SourceLines.Anchor.valueOnly("MISS")))
        .hasValue(4);
  }

  @Test
  @DisplayName("分支级定位命中指定分支内的同名键，而不是第一个分支的")
  void locatesKeyWithinSpecificBranch() throws IOException {
    // 两个分支都有 `events:` 键（这是 outcome 的常见写法）——
    // 按 Action 作用域定位只会命中第一个分支（这里第 10 行），那是「精确但错误」的行号。
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: otp.workflow.changed
                    - when: {equals: MISS}
                      then:
                        events: []
                """));

    OptionalInt first = lines.locateInBranch("submitResult", 0, "events");
    OptionalInt second = lines.locateInBranch("submitResult", 1, "events");

    assertThat(first).isPresent();
    assertThat(first.getAsInt()).isEqualTo(7);
    assertThat(second).isPresent();
    assertThat(second.getAsInt()).isEqualTo(11);
  }

  @Test
  @DisplayName("分支下标越界或作用域找不到时放弃定位，不给「精确但错误」的行号")
  void abandonsBranchLocationWhenIndexOutOfRange() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: otp.workflow.changed
                """));

    assertThat(lines.locateInBranch("submitResult", 5, "events")).isEmpty();
    assertThat(lines.locateInBranch("no-such-id", 0, "events")).isEmpty();
  }

  // ---------- 路径级定位 ----------

  @Test
  @DisplayName("路径级定位能穿过嵌套映射与序列，落到指定元素上")
  void locatesAlongPathThroughMappingAndSequence() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: otp.workflow.changed
                            payload: {}
                          - type: otp.task.completed
                            payload: {}
                """));

    OptionalInt located =
        lines.locateAt(
            "submitResult",
            List.of(SourceLines.Step.key("outcome"), SourceLines.Step.key("outcomes"), SourceLines.Step.index(0)),
            SourceLines.Anchor.keyOnly("events"));

    assertThat(located).isPresent();
    assertThat(located.getAsInt()).isEqualTo(7);
  }

  @Test
  @DisplayName("路径级定位在序列下标上区分同名元素")
  void locatesWithinSequenceElement() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: otp.workflow.changed
                            payload: {}
                          - type: otp.task.completed
                            payload: {}
                """));

    List<SourceLines.Step> path =
        List.of(
            SourceLines.Step.key("outcome"),
            SourceLines.Step.key("outcomes"),
            SourceLines.Step.index(0),
            SourceLines.Step.key("then"),
            SourceLines.Step.key("events"));

    OptionalInt first = lines.locateAt("submitResult", path, SourceLines.Anchor.keyAndValue("type", "otp.workflow.changed"));
    OptionalInt second = lines.locateAt("submitResult", path, SourceLines.Anchor.keyAndValue("type", "otp.task.completed"));

    assertThat(first).isPresent();
    assertThat(first.getAsInt()).isEqualTo(8);
    assertThat(second).isPresent();
    assertThat(second.getAsInt()).isEqualTo(10);
  }

  @Test
  @DisplayName("路径级定位命中多个候选时放弃定位，不取第一个冒充精确位置")
  void abandonsPathLocationWhenMultipleCandidates() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: border.unknown.thing
                            payload: {}
                          - type: border.unknown.thing
                            payload: {}
                """));

    OptionalInt located =
        lines.locateAt(
            "submitResult",
            List.of(
                SourceLines.Step.key("outcome"),
                SourceLines.Step.key("outcomes"),
                SourceLines.Step.index(0),
                SourceLines.Step.key("then"),
                SourceLines.Step.key("events")),
            SourceLines.Anchor.keyAndValue("type", "border.unknown.thing"));

    assertThat(located).isEmpty();
  }

  @Test
  @DisplayName("路径不存在时放弃定位（不伪造行号）")
  void abandonsPathLocationWhenPathDoesNotResolve() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                """));

    assertThat(
            lines.locateAt(
                "submitResult",
                List.of(SourceLines.Step.key("outcome"), SourceLines.Step.key("outcomes"), SourceLines.Step.index(0)),
                SourceLines.Anchor.keyOnly("events")))
        .isEmpty();
    assertThat(
            lines.locateAt(
                "submitResult",
                List.of(SourceLines.Step.key("outcome"), SourceLines.Step.key("outcomes"), SourceLines.Step.index(7)),
                SourceLines.Anchor.keyOnly("events")))
        .isEmpty();
  }

  @Test
  @DisplayName("路径级定位在作用域回退到整份文档时放弃定位")
  void abandonsPathLocationWhenScopeFallsBack() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: otp_other
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events: []
                """));

    assertThat(
            lines.locateAt(
                "no-such-id",
                List.of(
                    SourceLines.Step.key("outcome"),
                    SourceLines.Step.key("outcomes"),
                    SourceLines.Step.index(0),
                    SourceLines.Step.key("then")),
                SourceLines.Anchor.keyOnly("events")))
        .isEmpty();
  }

  @Test
  @DisplayName("分支级路径定位命中指定分支内的指定元素，而不是第一个分支的")
  void locatesAlongPathWithinSpecificBranch() throws IOException {
    // 两个分支的事件类型完全相同（设计文档 §5.6 的 submitInspectionResult 就是这样）——
    // 按 Action 作用域定位 keyAndValue("type", ...) 会命中第一个分支（这里第 9 行）。
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events:
                          - type: otp.task.completed
                            payload: {}
                    - when: {equals: MISS}
                      then:
                        events:
                          - type: otp.task.completed
                            payload: {}
                """));

    List<SourceLines.Step> path =
        List.of(SourceLines.Step.key("then"), SourceLines.Step.key("events"), SourceLines.Step.index(0));

    OptionalInt hit = lines.locateInBranchAt("submitResult", 0, path, SourceLines.Anchor.keyAndValue("type", "otp.task.completed"));
    OptionalInt miss = lines.locateInBranchAt("submitResult", 1, path, SourceLines.Anchor.keyAndValue("type", "otp.task.completed"));

    assertThat(hit).isPresent();
    assertThat(hit.getAsInt()).isEqualTo(8);
    assertThat(miss).isPresent();
    assertThat(miss.getAsInt()).isEqualTo(13);
  }

  @Test
  @DisplayName("分支级路径定位在分支下标越界时放弃定位")
  void abandonsBranchPathLocationWhenIndexOutOfRange() throws IOException {
    SourceLines lines =
        SourceLines.parse(
            write(
                """
                id: submitResult
                outcome:
                  field: request.result
                  outcomes:
                    - when: {equals: HIT}
                      then:
                        events: []
                """));

    assertThat(
            lines.locateInBranchAt(
                "submitResult",
                5,
                List.of(SourceLines.Step.key("then"), SourceLines.Step.key("events")),
                SourceLines.Anchor.keyOnly("events")))
        .isEmpty();
  }

  private static Path write(String content) throws IOException {
    Path file = Files.createTempFile("sourcelines", ".yaml");
    Files.writeString(file, content, StandardCharsets.UTF_8);
    file.toFile().deleteOnExit();
    return file;
  }
}
