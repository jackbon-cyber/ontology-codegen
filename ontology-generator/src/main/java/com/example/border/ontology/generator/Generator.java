package com.example.border.ontology.generator;

import java.io.IOException;

/** 生成器契约。 */
public interface Generator {

  /** 生成器名称（用于清单与日志）。 */
  String name();

  /**
   * 执行生成。
   *
   * @param ctx 生成上下文
   * @throws IOException 写出生成物失败时抛出
   */
  void generate(GeneratorContext ctx) throws IOException;
}
