import { build } from "esbuild";
import { copyFile } from "node:fs/promises";

const options = {
  bundle: true, minify: true, format: "iife", target: "es2022",
  loader: { ".ttf": "file" }, outdir: "public/monaco",
};

await build({
  ...options,
  globalName: "CodeFightMonaco",
  entryPoints: { editor: "scripts/monaco.js" },
});
await build({ ...options, entryPoints: { worker: "monaco-editor/editor/editor.worker" } });
await copyFile("node_modules/monaco-editor/LICENSE", "public/monaco/LICENSE.txt");
