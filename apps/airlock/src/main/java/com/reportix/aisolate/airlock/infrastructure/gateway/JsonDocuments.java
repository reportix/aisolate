package com.reportix.aisolate.airlock.infrastructure.gateway;

import java.util.Map;
import software.amazon.awssdk.core.SdkNumber;
import software.amazon.awssdk.core.document.Document;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A JSON value as the AWS SDK's {@link Document}, and back: a tool's parameters and a call's
 * arguments as Converse takes them, a tool use's input as OpenAI's arguments. Numbers keep the form
 * they were written in, both ways, so that {@code 0.70} stays {@code 0.70}; keys keep their order.
 */
final class JsonDocuments {

  /** Reads a number as it was written, as the gateway reads a request. */
  private static final JsonMapper NUMBERS =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private JsonDocuments() {}

  static Document toDocument(JsonNode json) {
    if (json.isObject()) {
      Document.MapBuilder map = Document.mapBuilder();
      for (Map.Entry<String, JsonNode> property : json.properties()) {
        map.putDocument(property.getKey(), toDocument(property.getValue()));
      }
      return map.build();
    }
    if (json.isArray()) {
      Document.ListBuilder list = Document.listBuilder();
      json.values().forEach(element -> list.addDocument(toDocument(element)));
      return list.build();
    }
    if (json.isString()) {
      return Document.fromString(json.stringValue());
    }
    if (json.isNumber()) {
      // As written: the node's text is the number's own
      return Document.fromNumber(SdkNumber.fromString(json.toString()));
    }
    if (json.isBoolean()) {
      return Document.fromBoolean(json.booleanValue());
    }
    return Document.fromNull();
  }

  static JsonNode toJson(Document document) {
    if (document.isMap()) {
      ObjectNode object = NODES.objectNode();
      document.asMap().forEach((key, value) -> object.set(key, toJson(value)));
      return object;
    }
    if (document.isList()) {
      ArrayNode array = NODES.arrayNode();
      document.asList().forEach(element -> array.add(toJson(element)));
      return array;
    }
    if (document.isString()) {
      return NODES.stringNode(document.asString());
    }
    if (document.isNumber()) {
      return number(document.asNumber().stringValue());
    }
    if (document.isBoolean()) {
      return NODES.booleanNode(document.asBoolean());
    }
    return NODES.nullNode();
  }

  /** The number as the SDK read it from Bedrock's JSON, its written form kept. */
  private static JsonNode number(String written) {
    JsonNode number = NUMBERS.readTree(written);
    if (!number.isNumber()) {
      throw new IllegalArgumentException("a document's number is not JSON's");
    }
    return number;
  }
}
