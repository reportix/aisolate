-- A tool server's client secret is a credential as a data source's login and a model's key are (docs/connectors.md).
ALTER TABLE credentials DROP CONSTRAINT credentials_kind_check;
ALTER TABLE credentials ADD CONSTRAINT credentials_kind_check CHECK (kind IN ('llm', 'ds', 'ts'));
