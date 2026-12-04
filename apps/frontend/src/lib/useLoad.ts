"use client";

import { useEffect, useEffectEvent, useState } from "react";
import { onApiError } from "./api";
import { getAccessToken } from "./auth";

/** One fetch whenever `key` changes, keeping the last data meanwhile; a failure goes to the banner. */
export function useLoad<T>(key: string, load: (token: string) => Promise<T>, fail: string) {
  const [data, setData] = useState<T | null>(null);
  const [banner, setBanner] = useState<string | null>(null);
  // Read through an effect event: pages pass `load` inline, so `key` alone says when to fetch.
  const fetchData = useEffectEvent(async () => load(await getAccessToken()));
  useEffect(() => {
    let cancelled = false;
    fetchData().then(
      (loaded) => {
        if (cancelled) return;
        setData(loaded);
        setBanner(null);
      },
      (e) => {
        if (!cancelled) onApiError(e, fail, { banner: setBanner });
      },
    );
    return () => {
      cancelled = true;
    };
  }, [key, fail]);
  return { data, setData, banner, setBanner };
}

/** A page of a list, and where the next one starts: null after the last. */
export type Paged<T> = { items: T[]; next: string | null };

/**
 * A list read a page at a time: the first whenever `key` changes, as useLoad reads it, and each
 * next one appended by `loadMore`. A failure of either goes to the banner.
 */
export function usePaged<T>(
  key: string,
  load: (token: string, cursor: string | null) => Promise<Paged<T>>,
  fail: string,
) {
  const { data, setData, banner, setBanner } = useLoad(key, (t) => load(t, null), fail);
  const [more, setMore] = useState(false);
  const loadMore = async () => {
    if (!data?.next) return;
    setMore(true);
    try {
      const page = await load(await getAccessToken(), data.next);
      setData({ items: [...data.items, ...page.items], next: page.next });
    } catch (e) {
      onApiError(e, fail, { banner: setBanner });
    } finally {
      setMore(false);
    }
  };
  return { data, banner, more, loadMore };
}
