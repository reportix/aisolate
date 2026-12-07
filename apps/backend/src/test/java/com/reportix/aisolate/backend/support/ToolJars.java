package com.reportix.aisolate.backend.support;

import com.reportix.aisolate.plugins.testing.PluginJars;
import java.util.List;

/**
 * Code that publishes the tools a lending test names, and nothing more: the names the models cannot
 * take, and an own tool named as the model would see a borrowed one, which no fixture plugin
 * publishes. Each tool reads acme_hr, as the HR tools do.
 */
public final class ToolJars {

  private ToolJars() {}

  /** The jar of one plugin, {@code com.example.lending.<className>}, publishing these tools. */
  public static byte[] publishing(String className, List<String> tools) {
    StringBuilder published = new StringBuilder();
    for (String tool : tools) {
      published
          .append(published.isEmpty() ? "" : ",\n")
          .append("new Tool(\"")
          .append(tool)
          .append("\", \"The ")
          .append(tool)
          .append(" tool.\", Map.of(), null)");
    }
    return PluginJars.buildPluginJar(
        new PluginJars.Plugin(
            "com.example.lending." + className,
            """
            package com.example.lending;

            import com.reportix.aisolate.sdk.*;
            import java.util.List;
            import java.util.Map;

            public class %1$s implements ToolPlugin {
              public String name() {
                return "%1$s";
              }

              public String dataSource() {
                return "acme_hr";
              }

              public List<Entity> entities() {
                return List.of();
              }

              public List<Tool> tools() {
                return List.of(%2$s);
              }
            }
            """
                .formatted(className, published)));
  }
}
