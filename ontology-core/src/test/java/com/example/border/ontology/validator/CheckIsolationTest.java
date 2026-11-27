package com.example.border.ontology.validator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 检查段隔离器的验证测试。
 *
 * <p>聚焦三件事：
 *
 * <ol>
 *   <li>意外异常（无论是 {@link RuntimeException} 还是 {@link Error}）都被转成一条失败项，
 *       而不是中断后续检查；
 *   <li>该失败项的 {@code file} 是<b>已登记的哨兵常量</b> {@link ValidationError#INTERNAL_FILE}，
 *       而不是任意占位字符串；
 *   <li>JVM 级错误（{@link VirtualMachineError} / {@link ThreadDeath}）<b>不被</b>吞掉。
 * </ol>
 */
class CheckIsolationTest {

  @Test
  @DisplayName("检查段抛出 RuntimeException 时记为失败项，异常不向外传播")
  void recordsRuntimeExceptionAsFailureItem() {
    List<ValidationError> errors = new ArrayList<>();

    CheckIsolation.run(
        "objectTypes",
        () -> {
          throw new IllegalStateException("boom");
        },
        errors::add);

    assertThat(errors).hasSize(1);
    assertThat(errors.get(0).itemId()).isEqualTo("objectTypes");
    assertThat(errors.get(0).reason()).contains("IllegalStateException").contains("boom");
  }

  @Test
  @DisplayName("检查段抛出 Error 时同样记为失败项，不中断其余检查")
  void recordsErrorAsFailureItemInsteadOfAborting() {
    List<ValidationError> errors = new ArrayList<>();
    List<String> completed = new ArrayList<>();

    CheckIsolation.run(
        "linkTypes",
        () -> {
          throw new NoSuchMethodError("unexpected linkage failure");
        },
        errors::add);
    CheckIsolation.run("actionTypes", () -> completed.add("actionTypes"), errors::add);

    assertThat(errors).hasSize(1);
    assertThat(errors.get(0).itemId()).isEqualTo("linkTypes");
    assertThat(errors.get(0).reason()).contains("NoSuchMethodError");
    assertThat(completed).containsExactly("actionTypes");
  }

  @Test
  @DisplayName("内部异常的 file 是已登记的哨兵常量 ValidationError.INTERNAL_FILE")
  void usesRegisteredFileSentinelConstant() {
    List<ValidationError> errors = new ArrayList<>();

    CheckIsolation.run(
        "functions",
        () -> {
          throw new RuntimeException("boom");
        },
        errors::add);

    ValidationError error = errors.get(0);
    assertThat(error.file()).isEqualTo(ValidationError.INTERNAL_FILE);
    assertThat(error.line()).isEqualTo(ValidationError.UNKNOWN_LINE);
    assertThat(error.hasLine()).isFalse();
  }

  @Test
  @DisplayName("哨兵常量是公开可引用的，且内部异常路径不硬编码字符串字面量")
  void sentinelConstantIsPubliclyAccessible() throws NoSuchFieldException {
    assertThat(ValidationError.INTERNAL_FILE).isNotBlank();
    // 该常量必须在 API 上公开（spec：哨兵值 SHALL 在 API 上公开为常量）。
    assertThat(ValidationError.class.getField("INTERNAL_FILE").getType()).isEqualTo(String.class);
    assertThat(ValidationError.class.getField("UNKNOWN_LINE").getType()).isEqualTo(int.class);
  }

  @Test
  @DisplayName("JVM 级错误不被吞掉，原样抛出")
  void doesNotSwallowVirtualMachineError() {
    List<ValidationError> errors = new ArrayList<>();

    assertThatThrownBy(
            () ->
                CheckIsolation.run(
                    "roles",
                    () -> {
                      throw new StackOverflowError("deep recursion");
                    },
                    errors::add))
        .isInstanceOf(StackOverflowError.class);

    assertThat(errors).as("致命错误不得被记成校验失败项").isEmpty();
  }

  @Test
  @DisplayName("isFatal 区分致命错误与普通 Error")
  void distinguishesFatalErrors() {
    assertThat(CheckIsolation.isFatal(new StackOverflowError())).isTrue();
    assertThat(CheckIsolation.isFatal(new OutOfMemoryError())).isTrue();
    assertThat(CheckIsolation.isFatal(new NoSuchMethodError())).isFalse();
    assertThat(CheckIsolation.isFatal(new IllegalStateException())).isFalse();
  }
}
