"use client";
import type { AirlockVersion } from "@/lib/api";
import { Menu, MenuRow } from "./AirlockPicker";

type Props = {
  /** The versions of the airlock that answers, in AIsolate's order. */
  versions: AirlockVersion[];
  selected: string;
  onPick: (version: string) => void;
};

/**
 * A second pill beside the airlock's: which of its versions answers. Only once there is a choice to
 * make; a lone version that answers is named in the airlock pill instead. An open chat whose version
 * is gone still has one to make, among what is left, a lone version included.
 */
export function VersionPicker({ versions, selected, onPick }: Props) {
  const chosen = versions.some((v) => v.version === selected);
  if (versions.length === 0 || (versions.length === 1 && chosen)) return null;
  const current = versions.find((v) => v.version === selected);
  const label = current?.version ?? "Choose a version";
  return (
    <Menu label={label} name={current ? `Version ${label}` : label}>
      {versions.map((v) => (
        <MenuRow
          key={v.version}
          label={v.version}
          hint={v.description}
          selected={v === current}
          onClick={() => onPick(v.version)}
        />
      ))}
    </Menu>
  );
}
