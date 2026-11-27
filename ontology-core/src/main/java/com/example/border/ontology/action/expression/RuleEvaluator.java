package com.example.border.ontology.action.expression;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 受限表达式求值器。
 *
 * <p>本体里的 {@code validation.rules} 是<b>数据</b>，不是代码，但它们会被直接求值，
 * 所以求值器必须是<b>受限</b>的：只支持一个封闭的小语法，<b>绝不能</b>使用 {@code eval}、
 * 脚本引擎或反射 —— 那些都会把「能写规则的本体作者」变成「能执行任意代码的人」。
 *
 * <p>支持的语法（仅此）：
 *
 * <pre>
 *   标识符路径 : target.&lt;field&gt; / request.&lt;field&gt; / context.&lt;field&gt;
 *   运算符     : &amp;&amp;  ||  !  ==  !=
 *   括号       : ( ... )
 *   字面量     : 字符串、null、true / false
 * </pre>
 *
 * <p><b>明确禁止</b>：方法调用（{@code target.x.callSomething()}）、赋值、算术运算，
 * 以及任何超出上述清单的语法。
 *
 * <p>实现方式是<b>递归下降解析器</b>，优先级自低到高：
 *
 * <pre>
 *   orExpr    := andExpr ( '||' andExpr )*
 *   andExpr   := cmpExpr ( '&amp;&amp;' cmpExpr )*
 *   cmpExpr   := unary ( ('==' | '!=') unary )?
 *   unary     := '!' unary | atom
 *   atom      := '(' orExpr ')' | 字面量 | 标识符路径
 * </pre>
 *
 * <p>方法调用的拦截点在<b>路径解析层</b>（{@code parsePath}）：
 * 解析完一段路径片段后若下一个字符是 {@code (}，立即抛 {@link ValidationException}。
 * 这层之所以能拦住，是因为受限语法里 {@code (} 只有「括号表达式」一种合法用法，
 * 而括号表达式只出现在原子层、且其前面不可能是路径片段。
 */
public interface RuleEvaluator {

  /**
   * 求值一个受限表达式。
   *
   * @param expr 表达式文本
   * @param ctx 执行上下文
   * @return 求值结果；表达式必须产出布尔值
   * @throws ValidationException 表达式含非法语法（含方法调用、赋值、算术运算）或结果非布尔时抛出
   */
  boolean evaluate(String expr, ActionContext ctx);

  /**
   * 创建求值器。
   *
   * @return 求值器
   */
  static RuleEvaluator create() {
    return new RestrictedRuleEvaluator();
  }

  /**
   * 受限语法求值器。
   *
   * <p>作为接口的静态嵌套类存在，保证本模块只新增简报列出的文件。
   */
  final class RestrictedRuleEvaluator implements RuleEvaluator {

    @Override
    public boolean evaluate(String expr, ActionContext ctx) {
      if (expr == null || expr.isBlank()) {
        throw new ValidationException("规则表达式不能为空");
      }
      ExpressionContext scope = ExpressionContext.of(ctx);
      Object result = new Parser(expr, scope).parse();
      if (!(result instanceof Boolean value)) {
        throw new ValidationException("规则表达式结果必须为布尔值: " + expr);
      }
      return value;
    }
  }

  /**
   * 递归下降解析器。
   *
   * <p>逐字符扫描，每一层只负责一种优先级；遇到无法识别的字符立即失败。
   */
  final class Parser {

    private final String src;
    private final ExpressionContext scope;
    private int pos;

    Parser(String src, ExpressionContext scope) {
      this.src = src;
      this.scope = scope;
    }

    /** 解析整个表达式并返回求值结果。 */
    Object parse() {
      skipWhitespace();
      Object value = parseOr();
      skipWhitespace();
      if (pos < src.length()) {
        throw error(describeLeftover());
      }
      return value;
    }

    /**
     * 描述解析完主体后剩下的多余内容。
     *
     * <p>把「赋值」和「算术运算」单独识别出来：这两种是本体作者最容易误写的语法，
     * 给一个专门的报错比笼统的「多余内容」有用得多。
     */
    private String describeLeftover() {
      char c = src.charAt(pos);
      if (c == '=') {
        return "不支持赋值运算";
      }
      if (c == '+' || c == '*' || c == '/' || c == '%') {
        return "不支持算术运算: '" + c + "'";
      }
      if (c == '-') {
        return "不支持算术运算: '-'";
      }
      return "表达式存在多余内容: '" + src.substring(pos) + "'";
    }

    // 优先级最低：||

    private Object parseOr() {
      Object left = parseAnd();
      while (consume("||")) {
        Object right = parseAnd();
        // 刻意不短路：两个操作数都必须是布尔值，否则表达式本身是错的，
        // 不该因为左操作数为 true 就放过一个非布尔的右操作数。
        boolean l = asBoolean(left);
        boolean r = asBoolean(right);
        left = l || r;
      }
      return left;
    }

    // 次低：&&

    private Object parseAnd() {
      Object left = parseComparison();
      while (consume("&&")) {
        Object right = parseComparison();
        boolean l = asBoolean(left);
        boolean r = asBoolean(right);
        left = l && r;
      }
      return left;
    }

    // 比较：== / !=

    private Object parseComparison() {
      Object left = parseUnary();
      if (consume("==")) {
        return Objects.equals(left, parseUnary());
      }
      if (consume("!=")) {
        return !Objects.equals(left, parseUnary());
      }
      return left;
    }

    // 一元：!

    private Object parseUnary() {
      if (consume("!")) {
        return !asBoolean(parseUnary());
      }
      return parseAtom();
    }

    // 原子：括号 / 字面量 / 标识符路径

    private Object parseAtom() {
      skipWhitespace();
      if (pos >= src.length()) {
        throw error("表达式不完整");
      }
      char c = src.charAt(pos);
      if (c == '(') {
        pos++;
        Object value = parseOr();
        skipWhitespace();
        if (pos >= src.length() || src.charAt(pos) != ')') {
          throw error("括号未闭合");
        }
        pos++;
        return value;
      }
      if (c == '\'' || c == '"') {
        return parseStringLiteral(c);
      }
      if (Character.isDigit(c) || c == '-') {
        return parseNumberLiteral();
      }
      if (Character.isLetter(c) || c == '_') {
        return parsePathOrKeyword();
      }
      throw error("不支持的字符: '" + c + "'");
    }

    private Object parseStringLiteral(char quote) {
      pos++;
      StringBuilder text = new StringBuilder();
      while (pos < src.length()) {
        char c = src.charAt(pos);
        if (c == '\\' && pos + 1 < src.length()) {
          pos++;
          text.append(src.charAt(pos));
          pos++;
          continue;
        }
        if (c == quote) {
          pos++;
          return text.toString();
        }
        text.append(c);
        pos++;
      }
      throw error("字符串字面量未闭合");
    }

    private Object parseNumberLiteral() {
      int start = pos;
      if (src.charAt(pos) == '-') {
        pos++;
      }
      boolean decimal = false;
      while (pos < src.length()) {
        char c = src.charAt(pos);
        if (Character.isDigit(c)) {
          pos++;
        } else if (c == '.' && !decimal) {
          decimal = true;
          pos++;
        } else {
          break;
        }
      }
      String text = src.substring(start, pos);
      try {
        return decimal ? (Object) Double.valueOf(text) : (Object) Integer.valueOf(text);
      } catch (NumberFormatException e) {
        throw error("数字字面量非法: " + text);
      }
    }

    /**
     * 解析标识符：关键字（{@code true} / {@code false} / {@code null}）或作用域路径。
     */
    private Object parsePathOrKeyword() {
      String word = readIdentifier();
      switch (word) {
      case "true":
        return Boolean.TRUE;
      case "false":
        return Boolean.FALSE;
      case "null":
        return null;
      default:
        break;
      }
      return parsePath(word);
    }

    /**
     * 解析作用域路径，如 {@code target.status}。
     *
     * <p><b>安全边界</b>：每读完一段路径片段，若下一个字符是 {@code (}，
     * 说明本体作者写了方法调用（如 {@code target.x.callSomething()}）——
     * 立即抛 {@link ValidationException}，不做任何求值。
     */
    private Object parsePath(String firstWord) {
      String scopeName = firstWord;
      if (!scopeName.equals("target")
          && !scopeName.equals("request")
          && !scopeName.equals("context")) {
        throw error(
            "标识符必须以 target. / request. / context. 开头，实际为: " + firstWord);
      }
      List<String> segments = new ArrayList<>();
      while (consume(".")) {
        skipWhitespace();
        if (pos >= src.length()
            || !(Character.isLetter(src.charAt(pos)) || src.charAt(pos) == '_')) {
          throw error("路径片段非法");
        }
        segments.add(readIdentifier());
        // 跳过空白后再判断，否则 `target.x . callSomething ()` 这类带空格的写法
        // 会绕过检查（虽然最终仍会因「多余内容」被拒，但报错信息会误导本体作者）。
        skipWhitespace();
        if (pos < src.length() && src.charAt(pos) == '(') {
          throw error("不支持方法调用: " + scopeName + "." + String.join(".", segments) + "()");
        }
      }
      if (segments.isEmpty()) {
        throw error("作用域路径缺少字段: " + scopeName);
      }
      return scope.lookup(scopeName, segments);
    }

    private String readIdentifier() {
      int start = pos;
      while (pos < src.length()) {
        char c = src.charAt(pos);
        if (Character.isLetterOrDigit(c) || c == '_') {
          pos++;
        } else {
          break;
        }
      }
      return src.substring(start, pos);
    }

    private boolean consume(String token) {
      skipWhitespace();
      if (!src.startsWith(token, pos)) {
        return false;
      }
      // `!=` 是比较运算符，不能被一元 `!` 抢走。
      if (token.equals("!") && src.startsWith("!=", pos)) {
        return false;
      }
      pos += token.length();
      return true;
    }

    private void skipWhitespace() {
      while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
        pos++;
      }
    }

    private boolean asBoolean(Object value) {
      if (value instanceof Boolean b) {
        return b;
      }
      throw error("该位置的运算对象必须为布尔值，实际为: " + describe(value));
    }

    private static String describe(Object value) {
      if (value == null) {
        return "null";
      }
      if (value instanceof Map<?, ?>) {
        return "map";
      }
      return value.getClass().getSimpleName() + "(" + value + ")";
    }

    private ValidationException error(String reason) {
      return new ValidationException("规则表达式非法: " + reason + "（位置 " + (pos + 1) + "）");
    }
  }
}
