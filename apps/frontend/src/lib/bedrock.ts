/**
 * The rules of a `bedrock` model the backend and the airlock share, as `BedrockModels` in
 * `libs/config` holds them: the AWS Region its URL names, and where Bedrock processes its
 * requests. Pinned by `conformance/cases/llm/bedrock.json`, which `bedrock.test.ts` reads.
 */

/** What a URL that names no Region is refused with, after the field's name. */
export const REGION_RULE =
  "names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in" +
  " https://bedrock-runtime.eu-central-1.amazonaws.com";

/** The geography codes an inference profile id starts with, measured on 2026-12-02. */
const GEOGRAPHIES = ["us", "us-gov", "eu", "apac", "au", "jp", "ca"];

/** The providers a plain model id starts with, measured on 2026-12-02. */
const MODEL_PROVIDERS = [
  "ai21",
  "amazon",
  "anthropic",
  "cohere",
  "deepseek",
  "google",
  "luma",
  "meta",
  "minimax",
  "mistral",
  "moonshot",
  "moonshotai",
  "nvidia",
  "openai",
  "qwen",
  "stability",
  "twelvelabs",
  "writer",
  "xai",
  "zai",
];

const REGION = /^[a-z]{2}(-[a-z]+)+-[0-9]+$/;

/** scheme://, an optional user, then an authority that does not open a bracket. */
const ENDPOINT = /^[a-zA-Z][a-zA-Z0-9+.-]*:\/\/(?:[^@/?#;]*@)?(?!\[)([^/?#;:]*)/;

/**
 * The Region `url` names: the label after its host's first `bedrock-runtime` or
 * `bedrock-runtime-fips` label, which covers the public, FIPS and private (VPC) endpoints; null
 * when the host names none.
 */
export function bedrockRegion(url: string): string | null {
  const host = ENDPOINT.exec(url.trim())?.[1];
  if (host === undefined) return null;
  const labels = host.toLowerCase().split(".");
  const at = labels.findIndex((l) => l === "bedrock-runtime" || l === "bedrock-runtime-fips");
  if (at < 0) return null;
  const region = labels[at + 1];
  return region !== undefined && REGION.test(region) ? region : null;
}

/** Where Bedrock processes `model`'s requests, as far as its id tells, in the words the deploy uses too. */
export function residencyNotice(model: string, url: string): string {
  const first = model.includes(".") ? model.slice(0, model.indexOf(".")) : "";
  if (!model.trim() || model.startsWith("arn:") || !first) return unknown(model);
  if (first === "global")
    return `${model} is a global profile: requests are processed in any commercial AWS Region.`;
  if (GEOGRAPHIES.includes(first))
    return (
      `${model} is a geography profile: requests are processed in one of the Regions of its` +
      ` geography, ${first}.`
    );
  if (!MODEL_PROVIDERS.includes(first)) return unknown(model);
  const region = bedrockRegion(url);
  return (
    `${model} is a model id: requests are processed in the Region of its URL` +
    (region === null ? "." : `, ${region}.`)
  );
}

const unknown = (model: string) =>
  `${model} is no model id or profile AIsolate can place: AWS decides where requests are` +
  " processed.";
