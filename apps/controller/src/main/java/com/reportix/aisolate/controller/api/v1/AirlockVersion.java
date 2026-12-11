package com.reportix.aisolate.controller.api.v1;

import com.reportix.aisolate.config.AirlockVersionDocument;
import io.fabric8.crd.generator.annotation.AdditionalPrinterColumn;
import io.fabric8.generator.annotation.ValidationRule;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Kind;
import io.fabric8.kubernetes.model.annotation.Plural;
import io.fabric8.kubernetes.model.annotation.Version;

/**
 * The API server refuses at admission what the loader would refuse a moment later: the CEL rules
 * below are the loader's field checks; references stay the reconciler's.
 *
 * <p>The {@code AirlockVersion} document as a custom resource, named {@code <airlock>-<version>};
 * one pod pair per version.
 */
@ValidationRule(
    value = "self.metadata.name == self.spec.airlock + '-' + self.spec.version",
    message = "metadata.name must be <airlock>-<version>")
@ValidationRule(
    value = "self.spec.version.matches('^[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?$')",
    message =
        "spec.version must be 1 to 31 lowercase letters, digits or dashes, starting and ending with"
            + " a letter or a digit")
// size(), not trim(): the API server's CEL cost budget; the loader still refuses a blank one. A
// gateway names neither: callers send it their own messages for the models it names. A connector
// names neither: it is never asked a question, its tool server answers the calls it relays.
@ValidationRule(
    value =
        "has(self.spec.gateway) || has(self.spec.connector) || (has(self.spec.llm) &&"
            + " size(self.spec.llm) > 0)",
    message = "spec.llm is required")
@ValidationRule(
    value =
        "has(self.spec.gateway) || has(self.spec.connector) || (has(self.spec.prompt) &&"
            + " size(self.spec.prompt) > 0)",
    message = "spec.prompt is required")
@ValidationRule(
    value =
        "!has(self.spec.gateway) || (has(self.spec.gateway.models) &&"
            + " size(self.spec.gateway.models) > 0)",
    message = "spec.gateway.models needs at least one model")
// A version is a chat version, a gateway or a connector. Tools and handler lists are left to the
// loader for a gateway, and a connector's llms, preLLM and postLLM too: the backend writes them
// empty on every version, and an empty list is no field. Of a connector's tools only their number
// is checked here (below): its tool server's lookup and each tool's name stay the loader's.
@ValidationRule(
    value =
        "!has(self.spec.gateway) || (!has(self.spec.llm) && !has(self.spec.prompt) &&"
            + " !has(self.spec.jar) && !has(self.spec.draft))",
    message = "a gateway names no llm, prompt, code or draft")
// A draft names its testers, an empty list included: without the list it would be refused by the
// loader only after the API server had stored it.
@ValidationRule(
    value = "!has(self.spec.draft) || has(self.spec.draft.testers)",
    message = "spec.draft.testers is required")
// has() and size() alone, never a walk, as on the Airlock: whether its tool server is one of its
// airlock's, and each tool's name, stay the loader's. A connector lends the tools it lists and
// nothing else: with none it would lend nothing, so an empty list is refused here.
@ValidationRule(
    value =
        "!has(self.spec.connector) || (has(self.spec.connector.toolServer) &&"
            + " size(self.spec.connector.toolServer) > 0)",
    message = "spec.connector.toolServer is required")
@ValidationRule(
    value =
        "!has(self.spec.connector) || (!has(self.spec.llm) && !has(self.spec.prompt) &&"
            + " !has(self.spec.jar) && !has(self.spec.draft) && !has(self.spec.gateway))",
    message = "a connector names no llm, prompt, code, draft or gateway")
@ValidationRule(
    value = "!has(self.spec.connector) || (has(self.spec.tools) && size(self.spec.tools) > 0)",
    message = "spec.tools: a connector lists at least one tool")
@Group("aisolate.dev")
@Version("v1")
@Kind("AirlockVersion")
@Plural("airlockversions")
@AdditionalPrinterColumn(name = "AIRLOCK", jsonPath = ".spec.airlock")
@AdditionalPrinterColumn(name = "VERSION", jsonPath = ".spec.version")
@AdditionalPrinterColumn(name = "PHASE", jsonPath = ".status.phase")
@AdditionalPrinterColumn(
    name = "READY",
    jsonPath = ".status.readyReplicas",
    type = AdditionalPrinterColumn.Type.INTEGER)
@AdditionalPrinterColumn(name = "REVISION", jsonPath = ".status.revision")
public class AirlockVersion extends CustomResource<AirlockVersionDocument.Spec, ResourceStatus>
    implements Namespaced {}
