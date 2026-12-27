import "@fontsource-variable/inter";
import "@fontsource/jetbrains-mono/latin-500.css";
import "@fontsource/jetbrains-mono/latin-600.css";
import "./lobby.css";

export const metadata = {
  title: "CodeFight · Live coding arena",
  description: "Play a coding duel, race with friends or practice together in a shared editor.",
};

export default function Layout({ children }: { children: React.ReactNode }) {
  return <html lang="en"><body>{children}</body></html>;
}
