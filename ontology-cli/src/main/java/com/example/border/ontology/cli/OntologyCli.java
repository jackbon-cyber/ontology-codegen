package com.example.border.ontology.cli;

import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/**
 * 本体命令行入口。
 *
 * <p>两个子命令：
 *
 * <ul>
 *   <li>{@code validate} —— 校验本体，不产出任何文件
 *   <li>{@code generate} —— 校验通过后生成代码
 * </ul>
 *
 * <p><b>退出码约定</b>（供 CI 判定）：
 *
 * <ul>
 *   <li>{@code 0} —— 成功
 *   <li>{@code 1} —— 校验未通过（本体有问题）
 *   <li>{@code 2} —— 执行错误（目录不存在、IO 失败等）
 * </ul>
 */
@Command(
    name = "ontology",
    mixinStandardHelpOptions = true,
    version = "ontology-codegen 0.1.0",
    description = "本体驱动代码生成 —— 校验本体并投影出应用代码",
    subcommands = {ValidateCommand.class, GenerateCommand.class})
public final class OntologyCli implements Callable<Integer> {

  /** 校验未通过时的退出码。 */
  public static final int EXIT_VALIDATION_FAILED = 1;

  /** 执行错误时的退出码。 */
  public static final int EXIT_EXECUTION_ERROR = 2;

  @Override
  public Integer call() {
    CommandLine.usage(this, System.out);
    return EXIT_EXECUTION_ERROR;
  }

  /**
   * 程序入口。
   *
   * @param args 命令行参数
   */
  public static void main(String[] args) {
    System.exit(new CommandLine(new OntologyCli()).execute(args));
  }
}
