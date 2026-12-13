# ADR-070: No Model Knowledge in the Plugin: Models, Request Settings and Prices Are Data

## Status

Accepted (2026-12-13, Norbert Bede): implemented in CLD-3145. Supersedes the "default when empty" model names and the
built-in temperature 0.7 of ADR-069, and the built-in prices of `ModelPrices` (ADR-013, CLD-3135).

## Date

2026-12-13

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

The plugin carried knowledge about specific models in Java:

- A fallback model per provider type (`claude-sonnet-4-20250514`, `anthropic.claude-3-5-sonnet-20241022-v2:0`,
  `llama3.2`, three embedding models). The Claude ones had been retired, so a provider without a model failed.
- Temperature 0.7 on every request; current Claude models reject it (Opus 5.5) or any non-default value
  (Sonnet 5.5).
- Thinking as a token budget only; current Claude models reject `budget_tokens` and think adaptively with an effort.
- Prices guessed from words in the model name (`opus`, `sonnet`, `gpt-4`), already out of date.

A first CLD-3145 draft replaced the old knowledge with new knowledge: current defaults and rules that read the Claude
version from the model ID. Every new model, platform prefix or hub would again need a build. Dev showed the limit:
the AI Hub there forwards Bedrock IDs, so no built-in Hub model could be right.

## Decision Drivers

- A new model needs a data change, not a build.
- The same code for every provider and platform (Anthropic API, Bedrock regions and inference profiles, a hub,
  Ollama).
- The administrator, who chose the model, decides what the request carries.
- Existing installations keep working after the upgrade.

## Considered Options

1. Built-in defaults and per-model rules in Java (the first draft).
2. Defaults and rules in the schema's `default` values, read at run time.
3. **No model knowledge in the plugin: the model is a required field, the request comes from the provider's
   settings alone, prices only from AIG_ModelPricing.**

## Decision Outcome

Option 3.

- **Models**: every provider names its chat model (`AIG_Provider.ModelName`) and its embedding model (setting
  `embeddingModel`). Without one, building the model fails with a message that names the field (server log); `AIErrorHandler` shows it in the chat as a configuration error. `AIDefaults` holds
  no model name (a unit test checks it).
- **Request**: built from `ProviderSettings` alone (`LangChain4jProviderFactory.MessagesRequest`,
  `bedrockParameters`); a key that is not set is not sent, so the model's own default applies.
  - `thinking`: `off`; `on` = a token budget set by the effort, temperature 1 (older models); `adaptive` = the model
    decides, guided by the effort (Claude 4.6 and later). Shown thinking is requested as `summarized`.
  - `effort`: `output_config.effort`, except with `on`, where it sets the budget.
  - `temperature`: sent only when set.
  - `maxTokens`: the answer, plus room for the thinking when thinking is `on` or `adaptive`.
  - Only the streaming chat requests thinking (ADR-033); thinking blocks always go back with tool results.
- **Prices**: only `AIG_ModelPricing`. A row prices every model ID that contains its name, case ignored (one row
  `claude-opus-5-5` prices `eu.anthropic.claude-opus-5-5`); the longest name wins. No row: cost 0, one warning per
  model, budgets do not count it.
- **Upgrade**: migration `202612131800_CLD-3145` writes down what each provider used until now, where that model
  still exists: Model Name `llama3.2` for Ollama and mock providers without one, `embeddingModel` in every
  provider's settings, and price rows (the 5.5 models and the former built-in estimates). Anthropic API, Bedrock and
  AI Hub providers without a Model Name stay empty: their former built-in models are retired, so they already failed;
  now the chat asks the user to contact the administrator, and the server log names the field to set. The plugin never changes a provider's model or cost on its own.

### Consequences

- Good: a new model, region or hub needs no build; the same request code serves every provider.
- Good: what is sent is visible in the provider's settings, not hidden in rules.
- Bad: the administrator must know what the model accepts, e.g. `"thinking":"adaptive"` and no `temperature` for
  current Claude models; SETTINGS.md lists the common cases.
- Bad: a model without a price row is not counted by budgets until someone adds the row.
- Bad: providers that set no temperature no longer send 0.7; the model's default applies.

## Rules for agents

- DO take the model from the provider (`ModelName`, `embeddingModel`) and fail with a clear message when it is empty.
- DO build request parameters from `ProviderSettings` only, and send a value only when it is set.
- DO add prices as AIG_ModelPricing rows (migration or the window), never in Java.
- DON'T add a model ID, a model family or a version check to the Java code, `AIDefaults` included.
- DON'T add a schema `default` for a setting the plugin does not send when it is empty.

## Links

- CLD-3145 (this decision), CLD-3146 / ADR-069 (settings as documents), CLD-3135 (usage and prices)
- ADR-013 (observability and cost tracking), ADR-033 (streaming and thinking timeline)
