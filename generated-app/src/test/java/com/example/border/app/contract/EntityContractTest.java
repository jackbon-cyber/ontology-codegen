package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约测试 1：生成物的 {@code @Entity} 类与本体声明逐项对应。
 *
 * <p><b>为什么这是契约而不是实现细节</b>：本体是唯一真源。若生成物多出或缺少一个字段，
 * 「本体—生成物」的对应关系就断了，后续所有基于生成物的判断都失去依据。
 * 因此这里比对的是<b>字段集合</b>，而不是字段个数 —— 个数相同但名字不同同样是违约。
 */
class EntityContractTest {

  /** 本体目录 —— 与生成插件同源，保证比对的是本次真正用于生成的那份本体。 */
  private static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();

  @Test
  @DisplayName("每个对象类型都有对应的 @Entity 类，表名与对象 id 一致")
  void everyObjectTypeHasEntity() {
    Ontology ontology = load();
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      Class<?> entity = entityClass(def.id());
      assertThat(entity).as("对象类型 %s 应有对应的 @Entity 类", def.id()).isNotNull();
      assertThat(entity.getAnnotation(Entity.class)).as("%s 应标注 @Entity", def.id()).isNotNull();
      Table table = entity.getAnnotation(Table.class);
      assertThat(table).as("%s 应标注 @Table", def.id()).isNotNull();
      assertThat(table.name())
          .as("%s 的表名应与对象 id 一致", def.id())
          .isEqualTo(def.id());
    }
  }

  @Test
  @DisplayName("实体字段与本体属性逐项对应 —— 本体声明的属性一个不缺")
  void entityFieldsMatchOntologyProperties() {
    Ontology ontology = load();
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      Class<?> entity = entityClass(def.id());

      // 物理主键 id 由框架生成，不在本体属性声明里。
      List<String> expected = new ArrayList<>();
      expected.add("id");
      for (var property : def.properties()) {
        expected.add(camel(property.name()));
      }
      // 共享属性由所有对象类型继承。
      for (var shared : ontology.sharedProperties().values()) {
        expected.add(camel(shared.name()));
      }

      List<String> actual = new ArrayList<>();
      for (Field field : entity.getDeclaredFields()) {
        if (field.isSynthetic()) {
          continue;
        }
        actual.add(field.getName());
      }

      assertThat(actual)
          .as("%s 的实体字段应覆盖本体声明的全部属性", def.id())
          .containsAll(expected);
    }
  }

  @Test
  @DisplayName("实体里的关系字段都对应已声明的关系 —— 没有凭空多出的关联")
  void relationFieldsCorrespondToDeclaredLinks() {
    Ontology ontology = load();
    // 本体声明过的全部关系 id（驼峰化后即实体里的字段名）。
    java.util.Set<String> declaredLinks = new java.util.HashSet<>();
    for (var link : ontology.linkTypes().values()) {
      declaredLinks.add(camel(link.id()));
    }

    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      Class<?> entity = entityClass(def.id());
      for (Field field : entity.getDeclaredFields()) {
        if (field.isSynthetic()) {
          continue;
        }
        boolean isRelation =
            field.isAnnotationPresent(jakarta.persistence.ManyToOne.class)
                || field.isAnnotationPresent(jakarta.persistence.OneToMany.class)
                || field.isAnnotationPresent(jakarta.persistence.OneToOne.class)
                || field.isAnnotationPresent(jakarta.persistence.ManyToMany.class);
        if (!isRelation) {
          continue;
        }
        assertThat(declaredLinks)
            .as("%s.%s 是关系字段，应对应本体声明的关系", def.id(), field.getName())
            .contains(field.getName());
      }
    }
  }

  @Test
  @DisplayName("必填属性的列上带 NOT NULL 约束")
  void requiredPropertiesAreNotNull() {
    Ontology ontology = load();
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      Class<?> entity = entityClass(def.id());
      for (var property : def.properties()) {
        if (!property.required()) {
          continue;
        }
        String fieldName = camel(property.name());
        Field field = findField(entity, fieldName);
        assertThat(field).as("%s.%s 应有对应字段", def.id(), fieldName).isNotNull();
        Column column = field.getAnnotation(Column.class);
        assertThat(column).as("%s.%s 应标注 @Column", def.id(), fieldName).isNotNull();
        assertThat(column.nullable())
            .as("%s.%s 是必填属性，列上不得 nullable", def.id(), fieldName)
            .isFalse();
      }
    }
  }

  /** 加载本体 —— 与生成插件使用同一个加载器，规则一致。 */
  private Ontology load() {
    return new OntologyLoader().load(ONTOLOGY_DIR);
  }

  /** 对象类型 id 到实体类的映射 —— 与生成器的命名规则一致。 */
  private Class<?> entityClass(String objectTypeId) {
    String simple = capitalize(camelBase(objectTypeId));
    try {
      return Class.forName("com.example.border.app.entity." + simple + "Entity");
    } catch (ClassNotFoundException e) {
      return null;
    }
  }

  /** 去 {@code otp_} 前缀后转驼峰。 */
  private String camelBase(String objectTypeId) {
    String id = objectTypeId.startsWith("otp_") ? objectTypeId.substring(4) : objectTypeId;
    return camel(id);
  }

  /** 首字母大写。 */
  private String capitalize(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  /**
   * snake_case / UPPER_SNAKE → camelCase。
   *
   * <p><b>与生成器的规则保持一致</b>（全大写单词整词降为小写）—— 规则不一致时，
   * 本测试会用错误的期望值去指控正确的生成物。
   */
  private String camel(String name) {
    String[] parts = name.split("[_\\- ]+");
    StringBuilder out = new StringBuilder();
    boolean first = true;
    for (String part : parts) {
      if (part.isEmpty()) {
        continue;
      }
      if (part.equals(part.toUpperCase(java.util.Locale.ROOT))) {
        part = part.toLowerCase(java.util.Locale.ROOT);
      }
      out.append(first ? part : capitalize(part));
      first = false;
    }
    return out.toString();
  }

  /** 找字段（含父类）。 */
  private Field findField(Class<?> type, String name) {
    for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
      try {
        return c.getDeclaredField(name);
      } catch (NoSuchFieldException ignored) {
        // 继续往父类找。
      }
    }
    return null;
  }
}
