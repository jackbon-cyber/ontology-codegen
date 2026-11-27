package com.example.border.ontology.generator.ulid;

/**
 * ULID 主键的格式判定。
 *
 * <p>ULID 是 26 字符的 Crockford Base32 编码：前 10 字符编码 48 位毫秒时间戳，
 * 后 16 字符编码 80 位随机数。字母表为 {@code 0123456789ABCDEFGHJKMNPQRSTVWXYZ}
 * —— 刻意排除 {@code I} / {@code L} / {@code O} / {@code U}（易与 1 / 0 混淆）。
 *
 * <p>种子数据必须携带<b>显式且合法</b>的 ULID 主键：主键列是 {@code id VARCHAR(26) NOT NULL}，
 * 种子若不带主键，导入必然失败；而生成器自行生成主键会让同一份种子在不同环境产生不同的主键，
 * 破坏可重现性。因此这里只做<b>判定</b>，不做生成。
 */
public final class UlidFormat {

  /** Crockford Base32 字母表（26 个字符，排除 I / L / O / U）。 */
  public static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

  /** ULID 长度：48 位时间戳（10 字符）+ 80 位随机数（16 字符）。 */
  public static final int LENGTH = 26;

  private UlidFormat() {}

  /**
   * 是否是合法 ULID。
   *
   * <p>判据有三项：长度为 26；全部字符落在 Crockford 字母表内；
   * 首字符在 {@code 0}-{@code 7} 之间（48 位时间戳的高位上限，超过 {@code 7} 即溢出）。
   */
  public static boolean isValid(String value) {
    if (value == null || value.length() != LENGTH) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      if (ALPHABET.indexOf(value.charAt(i)) < 0) {
        return false;
      }
    }
    char first = value.charAt(0);
    return first >= '0' && first <= '7';
  }
}
