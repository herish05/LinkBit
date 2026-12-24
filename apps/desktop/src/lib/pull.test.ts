import type { FsEntry, Transfer } from "@mdlink/types";
import { expect, test } from "vitest";
import { rows } from "./pull";

const f = (size: number, dir = false) => ({ path: String(size), name: "x", dir, size, modified: 0 }) as FsEntry;
const t = (state: string, done: number, total: number) => ({ state, done, total }) as Transfer;

test("each file shows its own progress", () => {
  const items = [f(100), f(200), f(50)];
  expect(rows(items, undefined).map((r) => r.at)).toEqual(["queued", "queued", "queued"]);
  expect(rows(items, t("active", 0, 350)).map((r) => r.at)).toEqual(["queued", "queued", "queued"]);
  expect(rows(items, t("active", 150, 350))).toEqual([{ at: "done" }, { at: "now", value: 0.25 }, { at: "queued" }]);
  expect(rows(items, t("paused", 100, 350)).map((r) => r.at)).toEqual(["done", "stopped", "stopped"]);
  expect(rows(items, t("failed", 150, 350)).map((r) => r.at)).toEqual(["done", "failed", "failed"]);
  expect(rows(items, t("done", 350, 350)).map((r) => r.at)).toEqual(["done", "done", "done"]);
});

test("folders share the overall progress", () => {
  expect(rows([f(100), f(0, true), f(10)], t("active", 200, 400))).toEqual([{ at: "done" }, { at: "now", value: 0.5 }, { at: "now", value: 0.5 }]);
});
