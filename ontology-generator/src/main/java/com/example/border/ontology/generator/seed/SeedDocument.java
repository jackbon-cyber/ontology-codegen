package com.example.border.ontology.generator.seed;

import com.example.border.ontology.loader.LoadException;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/**
 * 解析后的种子文件。
 *
 * <p>结构：{@code tenant} + {@code objects}（对象类型 id → 记录数组）。
 * 本类是 {@link SeedGenerator} 与 {@link com.example.border.ontology.generator.migration.MigrationGenerator}
 * <b>共享</b>的种子解析入口 —— 两处各解析一次必然漂移。
 */
public final class SeedDocument {

  private final String tenant;
  private final Map<String, List<Map<String, Object>>> objects;

  private SeedDocument(String tenant, Map<String, List<Map<String, Object>>> objects) {
    this.tenant = tenant;
    this.objects = objects;
  }

  /** 租户标识。 */
  public String tenant() {
    return tenant;
  }

  /** 全部对象类型的种子记录（保序）。 */
  public Map<String, List<Map<String, Object>>> objects() {
    return objects;
  }

  /** 某对象类型的种子记录（没有则空列表）。 */
  public List<Map<String, Object>> recordsFor(String objectTypeId) {
    return objects.getOrDefault(objectTypeId, List.of());
  }

  /** 读取并解析 {@code seed.yaml}。 */
  @SuppressWarnings("unchecked")
  public static SeedDocument load(Path seedFile) throws IOException {
    String file = seedFile.toAbsolutePath().normalize().toString();
    Map<String, Object> root;
    try (Reader reader = Files.newBufferedReader(seedFile, StandardCharsets.UTF_8)) {
      Object parsed = new Yaml().load(reader);
      if (!(parsed instanceof Map)) {
        throw new LoadException(file, 0, "种子文件必须是映射");
      }
      root = (Map<String, Object>) parsed;
    }

    Object tenantValue = root.get("tenant");
    String tenant = tenantValue == null ? null : String.valueOf(tenantValue);
    if (tenant == null || tenant.isBlank()) {
      throw new LoadException(file, 0, "种子文件缺少 tenant");
    }

    Map<String, List<Map<String, Object>>> objects = new LinkedHashMap<>();
    Object objectsNode = root.get("objects");
    if (objectsNode instanceof Map<?, ?> map) {
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        String objectTypeId = String.valueOf(entry.getKey());
        List<Map<String, Object>> records = new ArrayList<>();
        Object value = entry.getValue();
        if (value instanceof List<?> list) {
          for (Object item : list) {
            if (!(item instanceof Map)) {
              throw new LoadException(file, 0, "种子记录必须是映射: " + objectTypeId);
            }
            records.add((Map<String, Object>) item);
          }
        } else if (value != null) {
          throw new LoadException(file, 0, "对象的种子记录必须是列表: " + objectTypeId);
        }
        objects.put(objectTypeId, records);
      }
    } else if (objectsNode != null) {
      throw new LoadException(file, 0, "种子文件的 objects 必须是映射");
    }

    return new SeedDocument(tenant, objects);
  }
}
