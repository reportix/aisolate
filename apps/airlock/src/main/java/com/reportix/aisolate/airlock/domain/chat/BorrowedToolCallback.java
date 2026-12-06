package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.BorrowedTool;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * One tool another airlock lends the version, as the framework's loop may call it: offered under
 * {@code <airlock>__<tool>}, a model's tool names taking no slash, with the description and input
 * schema its lending airlock's list gave in this exchange. Running it is the exchange's business,
 * through the lending entry of {@code lending}.
 *
 * <p>Only a tool the version lists, borrowed.json names for its airlock and that airlock's list
 * holds for the person gets one: gate 3, as for the own tools. Any other name resolves to {@link
 * UnknownToolCallback}.
 *
 * @param spec the tool as the lending airlock's list gave it, its name the lending version's
 * @param lending the entry of borrowed.json the exchange read, whose url and secret the call uses
 */
record BorrowedToolCallback(
    McpToolClient.ToolSpec spec, BorrowedTool tool, Borrowed.Entry lending, ChatExchange exchange)
    implements ToolCallback {

  @Override
  public ToolDefinition getToolDefinition() {
    return ToolDefinition.builder()
        .name(tool.modelName())
        // The framework refuses a definition without a description: one the list left out would
        // otherwise fail the whole exchange, not this tool alone
        .description(
            spec.description() == null || spec.description().isBlank()
                ? tool.name()
                : spec.description())
        .inputSchema(spec.inputSchema())
        .build();
  }

  @Override
  public String call(String toolInput) {
    return exchange.runBorrowed(tool, lending, toolInput);
  }
}
