"use client";

import { Field, cx, fieldClass } from "@aisolate/ui";
import { useState, useSyncExternalStore } from "react";
import type { Conversations, Lending, Llm } from "@/lib/types";
import { conversationsOf } from "@/lib/scope";
import {
  validateMainLlm,
  validateName,
  validateRetentionDays,
  validateVersion,
} from "@/lib/validate";
import { RoleList, clientProblem, roleProblem } from "./RoleList";
import { FormColumn, useProblems, type Labels } from "./FormProblems";
import { LendingFields, type LendingOption, draftOf, lendingOf } from "./LendingFields";

export type Identity = {
  id?: string;
  name: string;
  description: string;
  /** A new version's LLM that answers, by id; only where the form asks for one. */
  llm?: string;
  /**
   * A space's developers and builders (e-mails) and the roles that may ask; only where the form
   * shows them.
   */
  developers?: string[];
  builders?: string[];
  roles?: string[];
  /**
   * An airlock's tool callers (OAuth client ids); only where the form shows them. Named as the
   * API names it, so a save spreads into the airlock's form and a server error finds its field.
   */
  tool_callers?: string[];
  /** An airlock's conversations setting; given, the form shows its two fields, and a space's has none. */
  conversations?: Conversations;
  /**
   * An airlock's lending as saved, null for none. Sent only by a form given the `lending` option;
   * named as the API names it, so a save spreads into the airlock's form.
   */
  lending?: Lending | null;
};

const emailProblem = (e: string) =>
  /^[^\s@]+@[^\s@]+$/.test(e) ? null : `${e}: an e-mail has one @ and no whitespace`;

const FIELDS: Labels = {
  id: "Id",
  name: "Name",
  llm: "Model",
  description: "Description",
  developers: "Developers",
  builders: "Builders",
  roles: "Roles",
  tool_callers: "Tool callers",
  "conversations.keep": "Keep conversations",
  "conversations.retention_days": "Remove after idle days",
  lending: "Lending",
};

/** The fields whose problems go by their prefix: a lending's problems name a place inside it. */
const BLOCKS = ["lending"];

type Props = {
  initial: Identity;
  /**
   * A space's or an airlock's id. A create page asks none: the backend makes it from the name. Once
   * saved it shows read-only, as GitLab's group ID, since every URL, endpoint and project's .env holds it.
   */
  id?: "new" | "fixed";
  /** With `id`: the field's label ("Space URL") and the path before the id ("/spaces/"). */
  url?: { label: string; path: string };
  /** A name fixed once created (a version's) shows on a desk ground and cannot be typed in. */
  nameReadOnly?: boolean;
  /** A version's name is a machine name, checked as the backend checks it. */
  versionName?: boolean;
  /** A new version's LLM to pick, from those its airlock sees. */
  llms?: Llm[];
  /**
   * The chip lists to show after the description: a space has developers, builders and roles, an
   * airlock roles and tool callers.
   */
  lists?: ("developers" | "builders" | "roles" | "toolCallers")[];
  /**
   * An airlock's lending fields: the versions it may name and what moving it to each would take.
   * Given, the form shows them and the save sends `lending`; absent (a create, a space, a version)
   * the save sends no `lending`, so the airlock's stored block goes back as read (airlockFormOf).
   */
  lending?: LendingOption;
  /** The primary's words: "Save space" on a new one, "Save" in place. */
  label: string;
  errors: string[];
  busy: boolean;
  onSubmit: (identity: Identity) => void;
  onCancel: () => void;
};

/**
 * The name and description of a space or an airlock (its URL read-only once saved), or of a
 * version (its name fixed once saved, its LLM picked when new): asked for on its create page, and
 * edited in place under its header. Everything else of the entity has a page of its own.
 */
export function IdentityForm({
  initial,
  id,
  url,
  nameReadOnly,
  versionName,
  llms,
  lists = [],
  lending,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: Props) {
  const [draft, setDraft] = useState({
    name: initial.name,
    description: initial.description,
    id: initial.id ?? "",
    llm: initial.llm ?? llms?.[0]?.id ?? "",
    developers: initial.developers ?? [],
    builders: initial.builders ?? [],
    roles: initial.roles ?? [],
    toolCallers: initial.tool_callers ?? [],
    keep: initial.conversations?.keep ?? false,
    days: initial.conversations?.retention_days?.toString() ?? "",
    lending: draftOf(initial.lending ?? null),
  });
  const showsConversations = initial.conversations !== undefined;
  // The host is the browser's; the server renders none, so hydration matches.
  const host = useSyncExternalStore(
    () => () => {},
    () => window.location.host,
    () => "",
  );
  const found = versionName
    ? [...validateVersion(draft.name), ...(llms ? validateMainLlm(draft.llm) : [])]
    : [
        ...validateName(draft.name),
        ...(showsConversations ? validateRetentionDays(draft.keep, draft.days) : []),
      ];
  const problems = useProblems(url ? { ...FIELDS, id: url.label } : FIELDS, found, errors, BLOCKS);

  return (
    <FormColumn
      problems={problems}
      onSubmit={() =>
        onSubmit({
          name: draft.name.trim(),
          description: draft.description.trim(),
          ...(llms && { llm: draft.llm }),
          ...(lists.includes("developers") && { developers: draft.developers }),
          ...(lists.includes("builders") && { builders: draft.builders }),
          ...(lists.includes("roles") && { roles: draft.roles }),
          ...(lists.includes("toolCallers") && { tool_callers: draft.toolCallers }),
          ...(showsConversations && { conversations: conversationsOf(draft.keep, draft.days) }),
          ...(lending && { lending: lendingOf(draft.lending, initial.lending ?? null) }),
        })
      }
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      <Field
        {...problems.field("name")}
        label="Name"
        help={
          versionName && !nameReadOnly
            ? "Lowercase letters, digits and dashes; the project's aisolate.yaml names it in version."
            : undefined
        }
      >
        <input
          {...problems.control("name")}
          className={cx(fieldClass, "read-only:bg-desk")}
          readOnly={nameReadOnly}
          value={draft.name}
          onChange={(e) => setDraft({ ...draft, name: e.target.value })}
        />
      </Field>
      {id === "fixed" && url && (
        <Field
          {...problems.field("id")}
          label={url.label}
          help="Made from the name when it was created. Every endpoint and each project's .env use it, so it cannot change."
        >
          <div className="flex">
            <span className="flex shrink-0 items-center rounded-l border border-r-0 border-control bg-desk px-3 text-sm text-ink-secondary">
              {host}
              {url.path}
            </span>
            <input
              {...problems.control("id")}
              className={cx(fieldClass, "rounded-l-none read-only:bg-desk")}
              readOnly
              value={draft.id}
            />
          </div>
        </Field>
      )}
      {llms && (
        <Field
          {...problems.field("llm")}
          label="Model"
          help="The model that answers, until aisolate deploy brings the one the project's aisolate.yaml names."
        >
          <select
            {...problems.control("llm")}
            className={fieldClass}
            value={draft.llm}
            onChange={(e) => setDraft({ ...draft, llm: e.target.value })}
          >
            {llms.map((l) => (
              <option key={l.id} value={l.id}>
                {l.id} · {l.model}
              </option>
            ))}
          </select>
        </Field>
      )}
      <Field {...problems.field("description")} label="Description" optional>
        {/* Three rows, as GitLab's project description; it stays one line of text when saved. */}
        <textarea
          {...problems.control("description")}
          rows={3}
          className={cx(fieldClass, "resize-y")}
          value={draft.description}
          onChange={(e) => setDraft({ ...draft, description: e.target.value })}
        />
      </Field>
      {lists.includes("developers") && (
        <Field
          {...problems.field("developers")}
          label="Developers"
          help="Who edits this space in the AIsolate UI (e-mails)"
          optional
        >
          <RoleList
            control={problems.control("developers")}
            value={draft.developers}
            onChange={(developers) => setDraft({ ...draft, developers })}
            check={emailProblem}
            placeholder="name@example.com, then Enter"
          />
        </Field>
      )}
      {lists.includes("builders") && (
        <Field
          {...problems.field("builders")}
          label="Builders"
          help="The e-mails of who builds versions from the versions a developer opened; they see the Build page and nothing else."
          optional
        >
          <RoleList
            control={problems.control("builders")}
            value={draft.builders}
            onChange={(builders) => setDraft({ ...draft, builders })}
            check={emailProblem}
            placeholder="name@example.com, then Enter"
          />
        </Field>
      )}
      {lists.includes("roles") && (
        <Field
          {...problems.field("roles")}
          label="Roles"
          help="Who may ask: the roles your identity provider puts in the token"
          optional
        >
          <RoleList
            control={problems.control("roles")}
            value={draft.roles}
            onChange={(roles) => setDraft({ ...draft, roles })}
            check={roleProblem}
            placeholder="a role, then Enter"
          />
        </Field>
      )}
      {lists.includes("toolCallers") && (
        <Field
          {...problems.field("tool_callers")}
          label="Tool callers"
          help="OAuth clients that may call this airlock's tools directly, by their exact client id. Rows leave AIsolate through them. None: the tools stay closed."
          optional
        >
          <RoleList
            control={problems.control("tool_callers")}
            value={draft.toolCallers}
            onChange={(toolCallers) => setDraft({ ...draft, toolCallers })}
            check={clientProblem}
            placeholder="a client id, then Enter"
          />
        </Field>
      )}
      {showsConversations && (
        <>
          <Field
            {...problems.field("conversations.keep")}
            label="Keep conversations"
            help="Each person's questions and answers are kept sealed, per conversation: the questions go to this airlock's memory handlers, the answers to no one but the person, in their history."
          >
            <input
              {...problems.control("conversations.keep")}
              type="checkbox"
              className="size-4 justify-self-start"
              checked={draft.keep}
              onChange={(e) => setDraft({ ...draft, keep: e.target.checked })}
            />
          </Field>
          <Field
            {...problems.field("conversations.retention_days")}
            label="Remove after idle days"
            optional
          >
            <input
              {...problems.control("conversations.retention_days")}
              type="text"
              inputMode="numeric"
              className={fieldClass}
              placeholder="the install's default"
              disabled={!draft.keep}
              value={draft.days}
              onChange={(e) => setDraft({ ...draft, days: e.target.value })}
            />
          </Field>
        </>
      )}
      {lending && (
        <LendingFields
          option={lending}
          stored={initial.lending ?? null}
          value={draft.lending}
          onChange={(next) => setDraft({ ...draft, lending: next })}
          control={problems.control("lending")}
          errors={problems.field("lending").errors}
        />
      )}
    </FormColumn>
  );
}
