package com.example.border.ontology.validator;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.Predicate;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/**
 * 源 YAML 的行号定位器。
 *
 * <p><b>为什么需要它</b>：{@code OntologyLoader} 的行号是<b>加载期</b>的（用于未知字段报错），
 * 校验期的新错误（引用完整性、基数、状态机、权限）没有现成的行号来源。本类用 SnakeYAML 的
 * {@code compose} 节点树重新解析本体文件，从而把「某个定义里的某个字段」定位到具体行。
 *
 * <p><b>定位策略</b>：先在文件中找到「作用域节点」——即带 {@code id: <itemId>} 的那个映射
 * （对象类型 / 关系 / 动作 / 函数 / 角色都以 {@code id} 为主键）；再在该作用域内按锚点查找：
 *
 * <ul>
 *   <li>{@link Mode#KEY_AND_VALUE} —— 键与值同时匹配（如 {@code target: otp_not_exists}），返回<b>键</b>所在行。
 *   <li>{@link Mode#KEY_ONLY} —— 只匹配键（如 {@code effects.update.set} 里的非法属性名本身是键）。
 *   <li>{@link Mode#VALUE_ONLY} —— 只匹配值（如枚举里的 {@code ARCHIVED}、{@code allow: [supervisor]}）。
 *   <li>{@link Mode#VALUE_ONLY_UNIQUE} —— 只匹配值，且<b>必须唯一命中</b>；命中多个时放弃定位。
 *   <li>{@link Mode#KEY_OR_VALUE} —— 键或值任一匹配即可，返回<b>最先出现</b>的那个位置。
 *       用于「属性名写在 flow-mapping 的值位置上」这类场景：
 *       {@code - {name: status, type: string}} 里 {@code status} 是值而不是键，
 *       {@link Mode#KEY_ONLY} 找不到它、{@link Mode#VALUE_ONLY} 却会在整份文件里撞上别的同名值。
 * </ul>
 *
 * <p><b>定义内的同名键问题</b>：同一个作用域里常有<b>同名键</b>（最典型的是每个 outcome 分支都有
 * {@code events:}，每个 transition 都有 {@code action:}，{@code effects.update.set} 与
 * {@code effects.create[].set} 都有同样的属性名键）。按作用域取<b>第一个</b>同名键会得到一个
 * 「<b>精确但错误</b>」的行号 —— 它指向另一个分支 / 另一个副作用块，比诚实的哨兵行号 0 更有害
 * （参见 spec 对行号的要求：不可定位时 SHALL 使用哨兵值，SHALL NOT 伪造精确行号）。
 *
 * <p>因此本类提供两套精确定位机制：
 *
 * <ul>
 *   <li>{@link #locateInBranch} / {@link #locateInBranchAt} —— 按 <b>outcome 分支下标</b> 圈定范围
 *       （分支顺序与模型层 {@code OutcomeDef.outcomes()} 严格一致，见下）。
 *   <li>{@link #locateAt} —— 按<b>路径</b>（{@link Step} 序列）圈定范围，可穿过嵌套映射与序列下标，
 *       精确到「某个分支里的第 N 个事件」「某个 transition」「某段 effects.set」这一级。
 * </ul>
 *
 * <p>两者都在<b>命中多个候选时放弃定位</b>（返回 {@link OptionalInt#empty()}）——
 * 绝不取第一个冒充精确位置。
 *
 * <p>找不到时返回 {@link OptionalInt#empty()}，调用方据此使用哨兵行号 {@code 0}——
 * <b>绝不伪造一个看起来精确的行号</b>。
 */
final class SourceLines {

  /** 锚点匹配方式。 */
  enum Mode {
    KEY_AND_VALUE,
    KEY_ONLY,
    VALUE_ONLY,
    VALUE_ONLY_UNIQUE,
    KEY_OR_VALUE
  }

  /** 锚点：待定位的键 / 值。 */
  record Anchor(String key, String value, Mode mode) {
    static Anchor keyAndValue(String key, String value) {
      return new Anchor(key, value, Mode.KEY_AND_VALUE);
    }

    static Anchor keyOnly(String key) {
      return new Anchor(key, null, Mode.KEY_ONLY);
    }

    static Anchor valueOnly(String value) {
      return new Anchor(null, value, Mode.VALUE_ONLY);
    }

    /**
     * 只匹配值，且<b>必须唯一命中</b>。
     *
     * <p>用于「这个取值在当前作用域里出现多次、无法判定指的是哪一处」的场景 ——
     * 命中多次时<b>放弃定位</b>（哨兵行号 0），而不是取第一个冒充精确位置。
     */
    static Anchor valueOnlyUnique(String value) {
      return new Anchor(null, value, Mode.VALUE_ONLY_UNIQUE);
    }

    /**
     * 键或值任一匹配即可。
     *
     * <p>用于属性名这类「值即键」的写法（flow-mapping 里的 {@code name: status}）。
     */
    static Anchor keyOrValue(String key) {
      return new Anchor(key, key, Mode.KEY_OR_VALUE);
    }
  }

  /**
   * 定位路径中的一步。
   *
   * <p>两种下钻方式：{@link #key(String...)} 按映射键下钻（必须是<b>直接子键</b>；
   * 多个候选键按给定顺序逐个尝试，第一个命中的生效），
   * {@link #index(int)} 按序列下标下钻。
   */
  record Step(List<String> keys, Integer index) {
    /** 按映射键下钻；多个候选键按顺序尝试（用于 {@code enum} / {@code enumValues} 这类同义键）。 */
    static Step key(String... keys) {
      return new Step(List.of(keys), null);
    }

    /** 按序列下标下钻（从 0 起）。 */
    static Step index(int index) {
      return new Step(List.of(), index);
    }
  }

  private final Node root;

  private SourceLines(Node root) {
    this.root = root;
  }

  /** 解析一个 YAML 文件；文件缺失或无法解析时返回 {@code null}（调用方降级为哨兵行号）。 */
  static SourceLines parse(Path file) {
    if (file == null || !Files.isRegularFile(file)) {
      return null;
    }
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      Node node = new Yaml().compose(reader);
      return node == null ? null : new SourceLines(node);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /**
   * 在文件中定位一个锚点。
   *
   * @param itemId 作用域定义 id（用 {@code id} 字段圈定范围）；为 {@code null} 时在整份文件内查找
   * @param anchor 锚点
   * @return 行号（1 起始）；定位不到时为空
   */
  OptionalInt locate(String itemId, Anchor anchor) {
    if (root == null || anchor == null) {
      return OptionalInt.empty();
    }
    Scope scope = scopeFor(itemId);
    if (scope.node() == null) {
      return OptionalInt.empty();
    }
    List<Integer> candidates = candidatesOf(scope.node(), anchor);
    if (candidates.isEmpty()) {
      return OptionalInt.empty();
    }
    if (anchor.mode() == Mode.VALUE_ONLY_UNIQUE && candidates.size() > 1) {
      // 这个取值在作用域里出现多次 —— 取第一个会得到一个「精确但错误」的行号，放弃定位。
      return OptionalInt.empty();
    }
    if (scope.fallback() && candidates.size() > 1) {
      // 作用域没找到而回退到整份文档，且命中多个候选 —— 取第一个会得到一个「精确但错误」的行号。
      // 这比诚实的哨兵行号 0 更有害，因此放弃定位。
      return OptionalInt.empty();
    }
    return OptionalInt.of(candidates.get(0));
  }

  /**
   * 在某个 <b>outcome 分支</b>内定位一个键的行号。
   *
   * <p><b>为什么需要分支级定位</b>：同一个 Action 的多个分支往往有<b>同名键</b>（最典型的是
   * 每个分支都有 {@code events:}）。按 Action 作用域定位 {@code events} 会命中<b>第一个</b>同名键
   * —— 那是<b>另一个分支</b>的行号，属于「精确但错误」的定位，比诚实的哨兵行号 0 更有害
   * （参见 spec 对行号的要求：不可定位时 SHALL 使用哨兵值，SHALL NOT 伪造精确行号）。
   *
   * <p>分支按 {@code outcome.outcomes} 序列的<b>下标</b>圈定 —— 与模型层
   * {@code OutcomeDef.outcomes()} 的列表顺序严格一致（加载器按序追加，不重排、不丢弃）。
   *
   * @param itemId 作用域定义 id（用 {@code id} 字段圈定范围）
   * @param branchIndex 分支下标（{@code outcome.outcomes} 中的序号，从 0 起）
   * @param key 分支内待定位的键（如 {@code events}）
   * @return 行号（1 起始）；定位不到时为空
   */
  OptionalInt locateInBranch(String itemId, int branchIndex, String key) {
    if (root == null || key == null || branchIndex < 0) {
      return OptionalInt.empty();
    }
    Scope scope = scopeFor(itemId);
    // 作用域回退到整份文档时无法确定分支下标对应哪个定义 —— 放弃定位。
    if (scope.node() == null || scope.fallback()) {
      return OptionalInt.empty();
    }
    List<Node> branches = outcomeBranches(scope.node());
    if (branchIndex >= branches.size()) {
      return OptionalInt.empty();
    }
    List<Integer> lines = keyLines(branches.get(branchIndex), key);
    if (lines.isEmpty()) {
      return OptionalInt.empty();
    }
    return OptionalInt.of(lines.get(0));
  }

  /**
   * 在<b>作用域内的指定路径</b>上定位一个锚点。
   *
   * <p><b>用途</b>：同名键散落在定义的多个子结构里时，用路径把它们区分开 ——
   * 例如「某个 transition 的 {@code action} 键」「{@code effects.create[1].set} 里的属性名键」。
   *
   * <p><b>候选唯一性</b>：路径圈定后若锚点仍命中<b>多个</b>位置，<b>放弃定位</b> ——
   * 取第一个会得到一个「精确但错误」的行号。
   *
   * @param itemId 作用域定义 id（用 {@code id} 字段圈定范围）
   * @param path 从作用域节点出发的下钻路径
   * @param anchor 锚点（在路径终点的节点内查找）
   * @return 行号（1 起始）；定位不到时为空
   */
  OptionalInt locateAt(String itemId, List<Step> path, Anchor anchor) {
    if (root == null || anchor == null || path == null) {
      return OptionalInt.empty();
    }
    Scope scope = scopeFor(itemId);
    // 作用域回退到整份文档时，路径的下标语义不再可靠 —— 放弃定位。
    if (scope.node() == null || scope.fallback()) {
      return OptionalInt.empty();
    }
    Node target = resolve(scope.node(), path);
    if (target == null) {
      return OptionalInt.empty();
    }
    return uniqueCandidate(target, anchor);
  }

  /**
   * 在<b>某个 outcome 分支内的指定路径</b>上定位一个锚点。
   *
   * <p>路径相对<b>分支节点</b>（即 {@code outcome.outcomes[i]} 那个映射），
   * 因此 {@code Step.key("then")}、{@code Step.key("events")}、{@code Step.index(0)} 能精确到
   * 「某个分支里的第 N 个事件」。
   *
   * <p>候选唯一性同 {@link #locateAt}：命中多个即放弃定位。
   *
   * @param itemId 作用域定义 id（用 {@code id} 字段圈定范围）
   * @param branchIndex 分支下标（{@code outcome.outcomes} 中的序号，从 0 起）
   * @param path 从分支节点出发的下钻路径
   * @param anchor 锚点（在路径终点的节点内查找）
   * @return 行号（1 起始）；定位不到时为空
   */
  OptionalInt locateInBranchAt(String itemId, int branchIndex, List<Step> path, Anchor anchor) {
    if (root == null || anchor == null || path == null || branchIndex < 0) {
      return OptionalInt.empty();
    }
    Scope scope = scopeFor(itemId);
    // 作用域回退到整份文档时无法确定分支下标对应哪个定义 —— 放弃定位。
    if (scope.node() == null || scope.fallback()) {
      return OptionalInt.empty();
    }
    List<Node> branches = outcomeBranches(scope.node());
    if (branchIndex >= branches.size()) {
      return OptionalInt.empty();
    }
    Node target = resolve(branches.get(branchIndex), path);
    if (target == null) {
      return OptionalInt.empty();
    }
    return uniqueCandidate(target, anchor);
  }

  /**
   * 在给定节点内按锚点定位，且<b>要求唯一命中</b>。
   *
   * <p>命中多个 ⇒ 放弃定位：这些位置在语义上无法区分，取第一个就是「精确但错误」。
   */
  private OptionalInt uniqueCandidate(Node node, Anchor anchor) {
    List<Integer> candidates = candidatesOf(node, anchor);
    if (candidates.size() != 1) {
      return OptionalInt.empty();
    }
    return OptionalInt.of(candidates.get(0));
  }

  /** 按锚点模式在给定节点内收集全部候选行号。 */
  private List<Integer> candidatesOf(Node node, Anchor anchor) {
    return switch (anchor.mode()) {
      case KEY_AND_VALUE -> keyAndValueLines(node, anchor.key(), anchor.value());
      case KEY_ONLY -> keyLines(node, anchor.key());
      case VALUE_ONLY, VALUE_ONLY_UNIQUE -> valueLines(node, anchor.value());
      case KEY_OR_VALUE -> keyOrValueLines(node, anchor.key());
    };
  }

  /**
   * 按路径逐级下钻，返回终点的节点。
   *
   * @return 终点节点；任一步无法解析（键不存在、不是映射 / 序列、下标越界）时返回 {@code null}
   */
  private Node resolve(Node scope, List<Step> path) {
    Node current = scope;
    for (Step step : path) {
      if (!step.keys().isEmpty()) {
        if (!(current instanceof MappingNode mapping)) {
          return null;
        }
        Node next = null;
        for (String key : step.keys()) {
          for (NodeTuple tuple : mapping.getValue()) {
            if (isScalar(tuple.getKeyNode(), key)) {
              next = tuple.getValueNode();
              break;
            }
          }
          if (next != null) {
            break;
          }
        }
        if (next == null) {
          return null;
        }
        current = next;
      } else {
        if (!(current instanceof SequenceNode sequence)) {
          return null;
        }
        int index = step.index() == null ? -1 : step.index();
        if (index < 0 || index >= sequence.getValue().size()) {
          return null;
        }
        current = sequence.getValue().get(index);
      }
    }
    return current;
  }

  /**
   * 取出作用域内 {@code outcome.outcomes} 的分支节点列表。
   *
   * <p>找不到 {@code outcome}（或其中没有 {@code outcomes}）时返回空列表 —— 调用方据此放弃定位。
   */
  private List<Node> outcomeBranches(Node scope) {
    List<Node> branches = new ArrayList<>();
    if (!(scope instanceof MappingNode mapping)) {
      return branches;
    }
    for (NodeTuple tuple : mapping.getValue()) {
      if (!isScalar(tuple.getKeyNode(), "outcome")
          || !(tuple.getValueNode() instanceof MappingNode outcome)) {
        continue;
      }
      for (NodeTuple outcomeTuple : outcome.getValue()) {
        if (!isScalar(outcomeTuple.getKeyNode(), "outcomes")
            || !(outcomeTuple.getValueNode() instanceof SequenceNode outcomes)) {
          continue;
        }
        branches.addAll(outcomes.getValue());
      }
    }
    return branches;
  }

  /**
   * 作用域定位结果。
   *
   * @param node 作用域节点
   * @param fallback 是否是<b>回退</b>到整份文档（作用域 id 未在文件中找到）
   */
  private record Scope(Node node, boolean fallback) {}

  /**
   * 找到带 {@code id: itemId} 的映射节点。
   *
   * <p>找不到时退回整份文档并标记为 {@code fallback} —— 此时候选行号必须唯一，
   * 否则取第一个会得到一个「精确但错误」的行号（可能是另一个定义的同名键）。
   */
  private Scope scopeFor(String itemId) {
    if (itemId == null || itemId.isBlank()) {
      return new Scope(root, false);
    }
    List<Node> found = new ArrayList<>();
    collectScopes(root, itemId, found);
    if (found.size() == 1) {
      return new Scope(found.get(0), false);
    }
    if (found.size() > 1) {
      // 同 id 的定义在同一份文件里出现多次 —— 作用域本身不唯一，放弃定位。
      return new Scope(null, false);
    }
    return new Scope(root, true);
  }

  /** 收集所有 {@code id: itemId} 的映射节点。 */
  private void collectScopes(Node node, String itemId, List<Node> out) {
    Deque<Node> stack = new ArrayDeque<>();
    stack.push(node);
    while (!stack.isEmpty()) {
      Node current = stack.pop();
      if (current instanceof MappingNode mapping) {
        for (NodeTuple tuple : mapping.getValue()) {
          if (isScalar(tuple.getKeyNode(), "id")
              && tuple.getValueNode() instanceof ScalarNode value
              && itemId.equals(value.getValue())) {
            out.add(mapping);
          }
          stack.push(tuple.getValueNode());
        }
      } else if (current instanceof SequenceNode sequence) {
        for (Node child : sequence.getValue()) {
          stack.push(child);
        }
      }
    }
  }

  /** 键与值同时匹配，返回<b>键</b>所在行。 */
  private List<Integer> keyAndValueLines(Node scope, String key, String value) {
    return keyLines(
        scope, tuple -> isScalar(tuple.getKeyNode(), key) && isScalar(tuple.getValueNode(), value));
  }

  /** 只匹配键，返回键所在行。 */
  private List<Integer> keyLines(Node scope, String key) {
    return keyLines(scope, tuple -> isScalar(tuple.getKeyNode(), key));
  }

  /** 匹配键并返回<b>值</b>所在行（而非键所在行）；只遍历 scope 的<b>后代</b>，不含 scope 自身。 */
  private List<Integer> valueLinesOfMatchedTuples(Node scope, Predicate<NodeTuple> matcher) {
    List<Integer> lines = new ArrayList<>();
    Deque<Node> stack = new ArrayDeque<>();
    pushChildren(scope, stack);
    while (!stack.isEmpty()) {
      Node current = stack.pop();
      if (current instanceof MappingNode mapping) {
        for (NodeTuple tuple : mapping.getValue()) {
          if (matcher.test(tuple)) {
            lines.add(lineOf(tuple.getValueNode()));
          }
        }
        for (NodeTuple tuple : mapping.getValue()) {
          stack.push(tuple.getValueNode());
        }
      } else if (current instanceof SequenceNode sequence) {
        for (Node child : sequence.getValue()) {
          stack.push(child);
        }
      }
    }
    lines.sort(Integer::compareTo);
    return lines;
  }

  /** 把 scope 的直接子节点压栈（映射的值为子节点，序列的元素为子节点）。 */
  private static void pushChildren(Node scope, Deque<Node> stack) {
    if (scope instanceof MappingNode mapping) {
      for (NodeTuple tuple : mapping.getValue()) {
        stack.push(tuple.getValueNode());
      }
    } else if (scope instanceof SequenceNode sequence) {
      for (Node child : sequence.getValue()) {
        stack.push(child);
      }
    }
  }

  /**
   * 键或值任一匹配即命中，返回<b>最优先</b>的那个位置。
   *
   * <p><b>优先级规则</b>（由高到低，同级内取最早的行号）：
   *
   * <ol>
   *   <li><b>显式名字声明</b> —— 值位置的命中，且其键就是 {@code name}
   *       （即 flow-mapping 里的 {@code - {name: status, ...}} 与块式 {@code - name: status}）。
   *       这是「这个 token 被当作名字写下来了」，语义相关性最强。
   *   <li><b>键位置命中</b> —— token 本身作键（{@code status: ...}）。
   *   <li><b>其他值位置命中</b> —— token 只是某个字段的<b>取值</b>
   *       （如 {@code stateField: status} 里的 {@code status} 是一个引用，不是名字声明）。
   * </ol>
   *
   * <p>旧实现把三组候选合并后取最小行号，无法区分「同名键」与「同名值」，
   * 可能给出一个次优行号（例如取到了 {@code stateField: status} 的引用行，
   * 而不是属性声明行）。新规则按语义相关性分组，组内仍取最早行号。
   *
   * <p>返回值列表包含<b>全部</b>候选（只是按优先级重排）——
   * 调用方据此在「作用域回退到整份文档」时判断候选是否唯一（唯一性检查不受优先级影响）。
   *
   * <p>同一行上的重复候选会被去重：唯一性检查关心的是「有多少个<b>不同的位置</b>」，
   * 而不是「命中了几次」。
   */
  private List<Integer> keyOrValueLines(Node scope, String key) {
    List<Integer> named = namedValueLines(scope, key);
    List<Integer> keys = keyLines(scope, key);
    List<Integer> others = otherValueLines(scope, key);
    List<Integer> lines = new ArrayList<>(named.size() + keys.size() + others.size());
    lines.addAll(named);
    lines.addAll(keys);
    lines.addAll(others);
    List<Integer> deduped = new ArrayList<>(lines.size());
    for (Integer line : lines) {
      if (!deduped.contains(line)) {
        deduped.add(line);
      }
    }
    return deduped;
  }

  /**
   * 「显式名字声明」的命中：键为 {@code name}、值为目标 token 的那些映射项的值所在行。
   *
   * <p>这覆盖了属性名的两种写法（flow-mapping 与块式）—— 两者都是 {@code name: <属性名>}。
   */
  private List<Integer> namedValueLines(Node scope, String value) {
    return valueLinesOfMatchedTuples(
        scope,
        tuple -> isScalar(tuple.getKeyNode(), "name") && isScalar(tuple.getValueNode(), value));
  }

  /**
   * 值位置的命中中，<b>排除</b>「键为 name」的那些 —— 即剩余的普通取值位置。
   */
  private List<Integer> otherValueLines(Node scope, String value) {
    List<Integer> all = valueLines(scope, value);
    List<Integer> named = namedValueLines(scope, value);
    List<Integer> remaining = new ArrayList<>(all);
    remaining.removeAll(named);
    return remaining;
  }

  /** 键匹配，收集全部命中行的键行号（按出现顺序）。 */
  private List<Integer> keyLines(Node scope, Predicate<NodeTuple> matcher) {
    List<Integer> lines = new ArrayList<>();
    Deque<Node> stack = new ArrayDeque<>();
    stack.push(scope);
    while (!stack.isEmpty()) {
      Node current = stack.pop();
      if (current instanceof MappingNode mapping) {
        for (NodeTuple tuple : mapping.getValue()) {
          if (matcher.test(tuple)) {
            lines.add(lineOf(tuple.getKeyNode()));
          }
        }
        for (NodeTuple tuple : mapping.getValue()) {
          stack.push(tuple.getValueNode());
        }
      } else if (current instanceof SequenceNode sequence) {
        for (Node child : sequence.getValue()) {
          stack.push(child);
        }
      }
    }
    lines.sort(Integer::compareTo);
    return lines;
  }

  /** 值可能出现在映射值位置，也可能在序列元素位置（如枚举取值）。 */
  private List<Integer> valueLines(Node scope, String value) {
    List<Integer> lines = new ArrayList<>();
    Deque<Node> stack = new ArrayDeque<>();
    stack.push(scope);
    while (!stack.isEmpty()) {
      Node current = stack.pop();
      if (current instanceof ScalarNode scalar && scalar.getValue().equals(value)) {
        lines.add(lineOf(current));
      }
      if (current instanceof MappingNode mapping) {
        for (NodeTuple tuple : mapping.getValue()) {
          stack.push(tuple.getValueNode());
        }
      } else if (current instanceof SequenceNode sequence) {
        for (Node child : sequence.getValue()) {
          stack.push(child);
        }
      }
    }
    lines.sort(Integer::compareTo);
    return lines;
  }

  private static boolean isScalar(Node node, String value) {
    return node instanceof ScalarNode scalar && scalar.getValue().equals(value);
  }

  /** 节点所在行号（1 起始）。 */
  private static int lineOf(Node node) {
    return node.getStartMark().getLine() + 1;
  }
}
