package com.example.border.app.agent;

import com.example.border.app.runtime.RuntimeActionEngineFactory;
import com.example.border.ontology.semantic.SemanticCatalog;
import org.springframework.stereotype.Service;

/**
 * 语义目录服务 —— 把本体投影成智能体看得懂的视图。
 *
 * <h2>它解决什么</h2>
 *
 * <p>智能体接到一个意图（「查这条船的布控指令」）时，第一步不是查数据，
 * 而是<b>弄清楚「有哪些实体、实体之间有什么关系、有哪些规则、能执行什么动作」</b>。
 * 本体 YAML 里这些信息全都有，但它们散在七个文件里，用的是本体的内部语言。
 * 本服务把它们聚成一份自洽的、结构化的视图。
 *
 * <h2>为什么每次都现算，而不是缓存</h2>
 *
 * <p>本体支持热加载 —— 改了 YAML 点一下「重载」，运行时立刻按新规则跑。
 * 若目录是缓存的，就会出现「目录说的还是旧版，动作跑的是新版」——
 * 智能体按旧语义决策，按新语义执行，那是最难查的一类不一致。
 *
 * <p>投影本身的成本很低（就是遍历几个 Map），不值得为它引入缓存失效逻辑。
 *
 * <h2>为什么不直接返回本体快照</h2>
 *
 * <p>本体快照是<b>本体的内部表示</b>：字段名是本体语言，结构是为加载器优化的。
 * 智能体需要的是<b>面向业务的语义</b> —— 「这个实体是干什么的」「这条边意味着什么」
 * 「这个动作需要哪些参数、会被谁审批」。这些信息在本体里是散落的，
 * 投影把它们组装起来。
 */
@Service
public class AgentCatalogService {

  private final RuntimeActionEngineFactory factory;

  public AgentCatalogService(RuntimeActionEngineFactory factory) {
    this.factory = factory;
  }

  /**
   * 完整语义目录 —— 智能体的「先查这个」。
   *
   * @return 语义目录
   */
  public SemanticCatalog catalog() {
    return SemanticCatalog.project(factory.currentOntology());
  }

  /**
   * 按对象类型 id 取语义视图。
   *
   * @param objectTypeId 对象类型 id
   * @return 语义视图；不存在时返回 {@code null}
   */
  public SemanticCatalog.ObjectType objectType(String objectTypeId) {
    return catalog().objectType(objectTypeId);
  }

  /**
   * 按关系类型 id 取语义视图。
   *
   * @param linkTypeId 关系类型 id
   * @return 语义视图；不存在时返回 {@code null}
   */
  public SemanticCatalog.LinkType linkType(String linkTypeId) {
    return catalog().linkType(linkTypeId);
  }

  /**
   * 按动作 id 取语义视图。
   *
   * @param actionId 动作 id
   * @return 语义视图；不存在时返回 {@code null}
   */
  public SemanticCatalog.Action action(String actionId) {
    return catalog().action(actionId);
  }
}
