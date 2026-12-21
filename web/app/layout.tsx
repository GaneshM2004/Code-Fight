import "@fontsource-variable/space-grotesk";
import "@fontsource/barlow-condensed/latin-800-italic.css";
import "@fontsource/jetbrains-mono/latin-600.css";
import "./lobby.css";

export const metadata = {
  title: "Code Fight • 1v1 Lobby",
  description: "Find a coding rival or invite a friend to a private room.",
};

export default function Layout({ children }: { children: React.ReactNode }) {
  return <html lang="en"><body>{children}</body></html>;
}
