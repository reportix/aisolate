"use client";

import {
  Banner,
  Button,
  EmptyRow,
  Field,
  Muted,
  Section,
  Table,
  TableSkeleton,
  Td,
  Th,
  Tr,
  buttonClass,
  cx,
  fieldClass,
  tableFrame,
} from "@aisolate/ui";
import Link from "next/link";
import { useState, type ReactNode } from "react";
import { BuiltVersionTable, type Step } from "@/components/BuiltVersionTable";
import { MonoChips } from "@/components/Definition";
import { PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { VersionCounts } from "@/components/VersionCounts";
import { api } from "@/lib/api";
import {
  MOST_NOTE_CHARS,
  actionsOnBuildPage,
  builtBy,
  chars,
  newBuildHref,
  settled,
} from "@/lib/build";
import { env } from "@/lib/env";
import { useSave } from "@/lib/scope";
import { plainErrors } from "@/lib/text";
import type { BuildSpace, BuiltVersion, OpenedVersion } from "@/lib/types";
import { useLoad } from "@/lib/useLoad";

/**
 * One space the viewer builds in: what is opened in it and the versions built in it they read, or
 * why those could not be read.
 */
type Part = { space: BuildSpace } & (
  { opened: OpenedVersion[]; versions: BuiltVersion[] } | { failed: string }
);

/** What opens above a space's versions, one at a time: a step that asks first, or a row's counts. */
type Panel = { kind: "ask" | "withdraw" | "counts"; spaceId: string; version: BuiltVersion };

const same = (a: BuiltVersion, b: BuiltVersion) =>
  a.airlock_id === b.airlock_id && a.version === b.version;

/**
 * Build: per space the viewer builds in, the versions a developer opened for building, then the
 * versions the viewer built there, with what each may do. A developer and the admin also reach the
 * space's publication requests.
 */
export default function BuildPage() {
  const me = useSession().email ?? "";
  // Its own list, not the shell's: the shell stands without it when it cannot be read.
  const { data, setData, banner, setBanner } = useLoad<Part[]>(
    "builder",
    async (t) => {
      const spaces = await api.build.spaces(t);
      return Promise.all(
        spaces.map(async (space): Promise<Part> => {
          // One space that cannot be read shows why in its section; the others load.
          const loaded = await settled(
            Promise.all([api.build.opened(t, space.id), api.build.list(t, space.id)]),
            `Could not load what is built in ${space.name}`,
          );
          if ("failed" in loaded) return { space, failed: loaded.failed };
          const [opened, versions] = loaded.data;
          return { space, opened, versions };
        }),
      );
    },
    "Could not load the versions you build",
  );
  const { errors, busy, save } = useSave(setBanner);
  const [panel, setPanel] = useState<Panel | null>(null);
  const problem = banner ?? (plainErrors(errors) || null);

  /** A step on a row; the row takes what the backend answers. */
  const take = (spaceId: string, v: BuiltVersion, step: Step, note = "") =>
    void save(
      (t) =>
        step === "ask"
          ? api.build.ask(t, spaceId, v.airlock_id, v.version, note)
          : api.build[step](t, spaceId, v.airlock_id, v.version),
      (saved) => {
        setData(
          (parts) =>
            parts &&
            parts.map((p) =>
              p.space.id === spaceId && "versions" in p
                ? { ...p, versions: p.versions.map((x) => (same(x, saved) ? saved : x)) }
                : p,
            ),
        );
        setPanel(null);
      },
    );

  return (
    <div className="grid gap-8">
      <PageHeader
        title="Build"
        description="Build versions of an airlock from those its developers opened, try them with the testers you name, then ask for their publication."
      />
      {problem && <SaveBanner message={problem} />}
      {!data && !banner && <TableSkeleton rows={3} cols={4} />}
      {data?.length === 0 && (
        <Muted>
          You build in no space yet: an admin names a space&apos;s builders on its page.
        </Muted>
      )}
      {data?.map((part) => {
        const { space } = part;
        return (
          <section key={space.id} aria-labelledby={`space-${space.id}`} className="grid gap-6">
            <header className="flex flex-wrap items-start justify-between gap-4">
              <div className="min-w-0">
                <h2 id={`space-${space.id}`} className="text-lg font-semibold tracking-snug">
                  {space.name}
                </h2>
                {space.description && (
                  <p className="max-w-2xl text-sm text-ink-secondary">{space.description}</p>
                )}
              </div>
              {space.caller_role !== "builder" && (
                <Link href={`/spaces/${space.id}/requests`} className={buttonClass("secondary")}>
                  Publication requests
                </Link>
              )}
            </header>
            {"failed" in part ? (
              <Banner message={part.failed} />
            ) : (
              <>
                <Section
                  title="Opened versions"
                  description="What you build from: a version starts with its prompt, its model and the tools it lists."
                >
                  <OpenedTable spaceId={space.id} opened={part.opened} />
                </Section>
                {panel?.spaceId === space.id && (
                  <PanelOf
                    panel={panel}
                    busy={busy}
                    onStep={(step, note) => take(space.id, panel.version, step, note)}
                    onClose={() => setPanel(null)}
                  />
                )}
                <Section
                  title="Your versions"
                  description="Only your testers can ask a draft. Once a developer approves it, everyone its airlock admits can."
                >
                  <BuiltVersionTable
                    spaceId={space.id}
                    // A developer and the admin read every builder's; this page lists the viewer's own.
                    versions={part.versions.filter((v) => builtBy(v, me))}
                    actionsOf={(v) => actionsOnBuildPage(v, me, space.caller_role, part.opened)}
                    chatUrl={env.chatUrl}
                    apiUrl={env.aisolateUrl}
                    busy={busy}
                    onAction={(v, step) =>
                      step === "ask" || step === "withdraw"
                        ? setPanel({ kind: step, spaceId: space.id, version: v })
                        : take(space.id, v, step)
                    }
                    onCounts={(v) => setPanel({ kind: "counts", spaceId: space.id, version: v })}
                    empty="You have built no version in this space yet."
                  />
                </Section>
              </>
            )}
          </section>
        );
      })}
    </div>
  );
}

/** The versions opened for building in a space: each with its airlock, description and tools. */
function OpenedTable({ spaceId, opened }: { spaceId: string; opened: OpenedVersion[] }) {
  return (
    <Table>
      <thead>
        <tr>
          <Th>Airlock</Th>
          <Th>Version</Th>
          <Th>Description</Th>
          <Th>Tools</Th>
          <Th>
            <span className="sr-only">Actions</span>
          </Th>
        </tr>
      </thead>
      <tbody>
        {opened.length === 0 && (
          <EmptyRow cols={5}>
            No version is opened for building here yet: a developer opens one on its page.
          </EmptyRow>
        )}
        {opened.map((o) => (
          <Tr key={`${o.airlock_id}/${o.version}`}>
            <Td>{o.airlock_name}</Td>
            <Td>{o.version}</Td>
            <Td className="max-w-md whitespace-normal!">
              {o.description || <span className="text-ink-tertiary">—</span>}
            </Td>
            <Td className="whitespace-normal!">
              <MonoChips names={o.tools.map((t) => t.name)} />
            </Td>
            <Td className="text-right">
              <Link
                href={newBuildHref(spaceId, o.airlock_id, o.version)}
                className={buttonClass("secondary")}
              >
                Build from this
              </Link>
            </Td>
          </Tr>
        ))}
      </tbody>
    </Table>
  );
}

type PanelProps = {
  panel: Panel;
  busy: boolean;
  onStep: (step: Step, note?: string) => void;
  onClose: () => void;
};

/** The panel a row opens: a note before asking, a confirmation before withdrawing, or its counts. */
function PanelOf({ panel, busy, onStep, onClose }: PanelProps) {
  const { kind, spaceId, version: v } = panel;
  if (kind === "counts") {
    return (
      <CountsOf key={`${v.airlock_id}/${v.version}`} spaceId={spaceId} v={v} onClose={onClose} />
    );
  }
  if (kind === "withdraw") {
    return (
      <Confirm
        title={`Withdraw ${v.version}?`}
        action="Withdraw"
        busy={busy}
        onConfirm={() => onStep("withdraw")}
        onCancel={onClose}
      >
        <p className="text-sm text-ink-secondary">
          It runs nothing any more, for good: nobody can ask it, and it cannot be restarted. It
          stays listed for the record.
        </p>
      </Confirm>
    );
  }
  return (
    <Ask key={`${v.airlock_id}/${v.version}`} v={v} busy={busy} onStep={onStep} onClose={onClose} />
  );
}

/** Asking for publication: the note for the reviewer, optional and at most 2000 characters. */
function Ask({
  v,
  busy,
  onStep,
  onClose,
}: {
  v: BuiltVersion;
  busy: boolean;
  onStep: PanelProps["onStep"];
  onClose: () => void;
}) {
  const [note, setNote] = useState("");
  const length = chars(note);
  const over = length > MOST_NOTE_CHARS;
  return (
    <Confirm
      title={`Ask for the publication of ${v.version}`}
      action="Ask for publication"
      busy={busy || over}
      onConfirm={() => onStep("ask", note)}
      onCancel={onClose}
    >
      <p className="text-sm text-ink-secondary">
        A developer of the space or the admin reviews it, with what it changes from {v.built_from},
        its testers and how many test exchanges ran. Until then it runs as a draft and cannot be
        edited.
      </p>
      <Field
        id="field-note"
        label="Note for the reviewer"
        optional
        errors={over ? [`note: at most ${MOST_NOTE_CHARS} characters, not ${length}`] : []}
      >
        <textarea
          id="field-note"
          aria-invalid={over || undefined}
          aria-describedby="field-note-error"
          // Opened from a row, the panel takes the focus where the builder types.
          autoFocus
          rows={4}
          className={cx(fieldClass, "resize-y")}
          value={note}
          onChange={(e) => setNote(e.target.value)}
        />
        <p className="justify-self-end text-xs text-ink-tertiary tabular-nums">
          {`${length} / ${MOST_NOTE_CHARS}`}
        </p>
      </Field>
    </Confirm>
  );
}

/** The counts of a row, loaded when asked for; numbers alone. */
function CountsOf({
  spaceId,
  v,
  onClose,
}: {
  spaceId: string;
  v: BuiltVersion;
  onClose: () => void;
}) {
  const { data, banner } = useLoad(
    `counts/${spaceId}/${v.airlock_id}/${v.version}`,
    (t) => api.build.counts(t, spaceId, v.airlock_id, v.version),
    "Could not load the counts",
  );
  return (
    <div className="grid gap-3">
      {banner && <Banner message={banner} />}
      <VersionCounts version={v.version} counts={data} onClose={onClose} />
    </div>
  );
}

type ConfirmProps = {
  title: string;
  /** The primary's words: what it does. */
  action: string;
  busy: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  children: ReactNode;
};

/** A step that asks first, above the list in the frame a row's panels open in. */
function Confirm({ title, action, busy, onConfirm, onCancel, children }: ConfirmProps) {
  return (
    <section aria-label={title} className={`${tableFrame} grid gap-4 p-5`}>
      <h2 className="text-base font-semibold tracking-snug">{title}</h2>
      {children}
      <div className="flex flex-wrap gap-2">
        <Button disabled={busy} onClick={onConfirm}>
          {action}
        </Button>
        <Button variant="secondary" onClick={onCancel}>
          Cancel
        </Button>
      </div>
    </section>
  );
}
