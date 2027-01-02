import { readFileSync } from "node:fs";
import { test, expect } from "@playwright/test";
import { openNavigation } from "./navigation";

const sample = readFileSync(
  new URL("../../docs/testdata/review-plan-preview.json", import.meta.url),
  "utf8",
);

test("previews the guide sample through the main navigation", async ({
  page,
}, info) => {
  if (info.project.name === "desktop") {
    await page.setViewportSize({ width: 1180, height: 800 });
  }
  await page.goto("/e2e/fixture.html");
  await openNavigation(page, "手順プレビュー");
  const input = page.getByRole("textbox", { name: "手順書の JSON" });
  const validate = page.getByRole("button", { name: "検証してプレビュー" });
  await input.fill(sample);
  await validate.click();
  const preview = page.getByRole("region", { name: "プレビュー" });
  await expect(preview.getByRole("heading", { level: 3 })).toHaveText([
    "草稿を作る",
    "仕様の観点で確認する",
    "テストの観点で確認する",
    "指摘を整理する",
  ]);
  await expect(preview.getByText("draft / guide", { exact: true })).toHaveCount(
    2,
  );
  await expect(preview.getByText("テストレビュー班（例）")).toBeVisible();
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth),
  ).toBeLessThanOrEqual(await page.evaluate(() => innerWidth));

  await input.fill(
    sample.replace('"outputId": "guide"', '"outputId": "missing"'),
  );
  await expect(preview).toHaveCount(0);
  await validate.click();
  await expect(page.getByRole("alert")).toContainText(
    "$.steps[1].inputs[0].from.outputId",
  );
  await openNavigation(page, "作業一覧");
  await expect(
    page.getByRole("heading", { name: "Task Manager" }),
  ).toBeVisible();
  await openNavigation(page, "手順プレビュー");
  await expect(input).toHaveValue("");
  if (info.project.name === "desktop") {
    const connection = page.getByRole("button", { name: "接続を確認" });
    await connection.scrollIntoViewIfNeeded();
    await expect(connection).toBeInViewport({ ratio: 1 });
  }
});
