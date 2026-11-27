package com.example.border.ontology.generator.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Task 5 ↔ Task 6 的<b>跨包复用契约</b>守护。
 *
 * <p>Task 6（{@code com.example.border.ontology.generator.migration}）必须复用
 * {@link RelationPlan} 判定外键归属，不得自行重写一套 —— 否则两处逻辑漂移，
 * 会产出指向不存在列的<b>悬空外键约束</b>。
 *
 * <p>但 {@code RelationPlan} 此前<b>没有一个 public 成员</b>，该契约在编译期即不可满足
 * ⇒ Task 6 只能自己重写。本测试用反射把「哪些成员必须 public、哪些必须保持包级私有」
 * 钉死，防止可见性再次被收窄。
 */
class RelationPlanVisibilityTest {

  @Test
  @DisplayName("跨包契约：Task 6 需要的 4 个成员必须是 public")
  void task6FacingMembersArePublic() throws Exception {
    Method of = RelationPlan.class.getMethod("of", Ontology.class);
    Method owners = RelationPlan.class.getMethod("foreignKeyOwners");
    Method table = RelationPlan.class.getMethod("foreignKeyTable", LinkTypeDef.class);
    Method column = RelationPlan.class.getMethod("foreignKeyColumn", LinkTypeDef.class);

    assertThat(Modifier.isPublic(of.getModifiers()))
        .as("RelationPlan.of(Ontology) 必须 public —— Task 6 在别的包里构建它")
        .isTrue();
    assertThat(Modifier.isPublic(owners.getModifiers()))
        .as("RelationPlan.foreignKeyOwners() 必须 public —— Task 6 据此建外键约束")
        .isTrue();
    assertThat(Modifier.isPublic(table.getModifiers()))
        .as("RelationPlan.foreignKeyTable(link) 必须 public —— Task 6 需要外键所在表名")
        .isTrue();
    assertThat(Modifier.isPublic(column.getModifiers()))
        .as("RelationPlan.foreignKeyColumn(link) 必须 public —— Task 6 需要外键列名")
        .isTrue();
  }

  @Test
  @DisplayName("暴露最小必要面：其余成员保持包级私有")
  void internalMembersStayPackagePrivate() throws Exception {
    Method ofCollection =
        RelationPlan.class.getDeclaredMethod("of", java.util.Collection.class);
    Method owns = RelationPlan.class.getDeclaredMethod("ownsForeignKey", LinkTypeDef.class);

    assertThat(Modifier.isPublic(ofCollection.getModifiers()))
        .as("of(Collection) 是内部构造入口，Task 6 只需 of(Ontology) —— 不必扩大暴露面")
        .isFalse();
    assertThat(Modifier.isPublic(owns.getModifiers()))
        .as("ownsForeignKey 是内部判定细节，Task 6 用 foreignKeyOwners() 即可 —— 不必扩大暴露面")
        .isFalse();
  }
}
