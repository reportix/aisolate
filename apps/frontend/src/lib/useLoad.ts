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

/** A list as usePaged holds it: its pages so far, and the key they were read for. */
type Held<T> = Paged<T> & { key: string };

/**
 * The next page, appended to the list it was read for. A list read again for another key since,
 * after a step or a filter, stays as it is: a late page of the old list would overwrite it.
 */
export const appendPage =
  <T>(key: string, page: Paged<T>) =>
  (list: Held<T> | null): Held<T> | null =>
    list?.key === key ? { key, items: [...list.items, ...page.items], next: page.next } : list;

/**
 * A list read a page at a time: the first whenever `key` changes, as useLoad reads it, and each
 * next one appended by `loadMore` (appendPage). A failure of either goes to the banner.
 */
export function usePaged<T>(
  key: string,
  load: (token: string, cursor: string | null) => Promise<Paged<T>>,
  fail: string,
) {
  const { data, setData, banner, setBanner } = useLoad<Held<T>>(
    key,
    async (t) => ({ ...(await load(t, null)), key }),
    fail,
  );
  const [more, setMore] = useState(false);
  const loadMore = async () => {
    if (!data?.next) return;
    setMore(true);
    try {
      const page = await load(await getAccessToken(), data.next);
      setData(appendPage(data.key, page));
    } catch (e) {
      onApiError(e, fail, { banner: setBanner });
    } finally {
      setMore(false);
    }
  };
  return { data, banner, more, loadMore };
}
