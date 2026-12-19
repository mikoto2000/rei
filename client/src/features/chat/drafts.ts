import type { RunMode } from "../../entities/models";

export type Draft = {
  message: string;
  mode: RunMode | "AUTO" | "INTERVENTION";
  targetRun: string;
};

export const emptyDraft: Draft = {
  message: "",
  mode: "AUTO",
  targetRun: "",
};
