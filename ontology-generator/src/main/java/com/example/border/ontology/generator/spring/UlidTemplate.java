package com.example.border.ontology.generator.spring;

/**
 * ULID 生成器模板。
 *
 * <p>产出 {@code com.example.border.app.support.UlidGenerator} —— 一个**纯 JDK** 的 ULID 实现：
 * 48 位毫秒时间戳 + 80 位 {@code SecureRandom} 随机数，编码为 26 字符的 Crockford Base32。
 *
 * <p>不使用第三方 ULID 库 —— 编码逻辑只有几十行，且生成物侧不应为了一个主键引入依赖。
 *
 * <p>关键性质（与 UUID 变通实现的本质差别）：
 *
 * <ul>
 *   <li>字母表是 Crockford Base32（{@code 0123456789ABCDEFGHJKMNPQRSTVWXYZ}，排除 I/L/O/U），
 *       不是十六进制；
 *   <li>前 10 字符编码 48 位时间戳 ⇒ **字典序即时间序**，主键可作为索引前缀；
 *   <li>同毫秒内的多次调用靠 80 位随机数区分，不会撞号。
 * </ul>
 */
public final class UlidTemplate {

  private UlidTemplate() {}

  /** 生成物的包名（相对 {@code generated/} 的目录）。 */
  static String packagePath() {
    return SpringGenerator.packagePath("support");
  }

  /** 生成物文件名。 */
  static String fileName() {
    return "UlidGenerator.java";
  }

  /** 渲染 ULID 生成器源码（不含溯源首行）。 */
  public static String render() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".support;\n\n");
    body.append(BODY);
    return body.toString();
  }

  /** 生成器正文（纯静态文本，与包名无关）。 */
  private static final String BODY =
      """
      import java.security.SecureRandom;

      /**
       * ULID 生成器。
       *
       * <p>ULID = 48 位毫秒时间戳 + 80 位随机数，编码为 26 字符的 Crockford Base32。
       * 前 10 字符编码时间戳，因此**字典序即时间序** —— 可直接用作聚簇索引主键。
       *
       * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。
       */
      public final class UlidGenerator {

        /** Crockford Base32 字母表（排除 I、L、O、U 以避免手抄与朗读歧义）。 */
        private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

        /** 随机源：用 SecureRandom，避免同一毫秒内的主键可预测。 */
        private static final SecureRandom RANDOM = new SecureRandom();

        private UlidGenerator() {}

        /**
         * 生成一个新的 ULID。
         *
         * @return 26 字符的 ULID 字符串
         */
        public static String newUlid() {
          byte[] randomness = new byte[10];
          RANDOM.nextBytes(randomness);
          return encode(System.currentTimeMillis(), randomness);
        }

        /**
         * 把 48 位时间戳与 80 位随机数编码为 26 字符的 Crockford Base32。
         *
         * @param timestamp 毫秒时间戳（低 48 位有效）
         * @param randomness 10 字节随机数（80 位）
         * @return 26 字符的 ULID 字符串
         */
        public static String encode(long timestamp, byte[] randomness) {
          StringBuilder sb = new StringBuilder(26);
          // 前 10 字符：48 位时间戳，每字符 5 位。
          for (int i = 9; i >= 0; i--) {
            sb.append(ALPHABET[(int) ((timestamp >>> (i * 5)) & 0x1F)]);
          }
          // 后 16 字符：80 位随机数，拆成两个 40 位字，各 8 个字符。
          long high = 0;
          long low = 0;
          for (int i = 0; i < 5; i++) {
            high = (high << 8) | (randomness[i] & 0xFFL);
          }
          for (int i = 5; i < 10; i++) {
            low = (low << 8) | (randomness[i] & 0xFFL);
          }
          for (int i = 7; i >= 0; i--) {
            sb.append(ALPHABET[(int) ((high >>> (i * 5)) & 0x1F)]);
          }
          for (int i = 7; i >= 0; i--) {
            sb.append(ALPHABET[(int) ((low >>> (i * 5)) & 0x1F)]);
          }
          return sb.toString();
        }
      }
      """;
}
