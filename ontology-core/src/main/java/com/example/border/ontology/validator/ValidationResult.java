package com.example.border.ontology.validator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 校验结果。
 *
 * <p>一次校验<b>聚合全部失败项</b>：{@code errors()} 里是所有问题，{@link #isValid()} 只在没有任何错误时
 * 才为 {@code true}。校验器<b>不会</b>在首个失败处中断。
 *
 * <p>{@code warnings} 是与错误分离的<b>提示</b>通道：用于「当前环境不足以判定」的情形（例如实现类尚未编译），
 * 这些情形不构成失败，因此不进入 {@code errors()}。
 *
 * <p><b>关于 {@code warnings} 的形状</b>：它目前是裸 {@code List<String>}，
 * <b>不携带</b> file / line / itemId —— 这是本轮刻意保留的取舍：
 * 提示的当前用途都是「说明某个检查无法判定」这一句整体说明（如「类在 classpath 上但链接失败」），
 * 它们天然指向一条已存在的失败项或整个本体，没有独立的定位需求；
 * 而把它做成结构化类型会牵动所有 {@code ValidationResult} 的构造点，
 * 收益不抵改动面。若将来出现「提示也需要精确定位」的需求，再升级为结构化类型。
 *
 * <p>规范形状是 {@code ValidationResult(List<ValidationError> errors)} —— 单参构造保留给只需要错误集的
 * 调用方（{@link #warnings()} 为空）。
 *
 * @param errors 全部失败项（不可变）
 * @param warnings 全部提示（不可变）
 */
public record ValidationResult(List<ValidationError> errors, List<String> warnings) {

  public ValidationResult {
    errors = errors == null ? List.of() : List.copyOf(errors);
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }

  /** 只带错误集的构造（无提示）。 */
  public ValidationResult(List<ValidationError> errors) {
    this(errors, List.of());
  }

  /** 没有失败项时为 {@code true}。 */
  public boolean isValid() {
    return errors.isEmpty();
  }

  /** 失败项数量。 */
  public int errorCount() {
    return errors.size();
  }

  /** 提示数量。 */
  public int warningCount() {
    return warnings.size();
  }

  /** 一行式摘要。 */
  public List<String> describeAll() {
    List<String> lines = new ArrayList<>();
    for (ValidationError error : errors) {
      lines.add(error.describe());
    }
    for (String warning : warnings) {
      lines.add("[警告] " + warning);
    }
    return Collections.unmodifiableList(lines);
  }
}
