export const tiers = { ANY:"Any", EASY:"Easy", MEDIUM:"Medium", HARD:"Hard" };
export type Tier = keyof typeof tiers;
export const duration = { ANY:"10–60 min", EASY:"10 min", MEDIUM:"30 min", HARD:"60 min" };
export class ApiError extends Error {
  constructor(public status: number, message: string) { super(message); }
}

export async function request<T>(path: string, body?: object): Promise<T> {
  const response = await fetch("/api/" + path, {
    method: body ? "POST" : "GET",
    headers: { "X-Code-Fight": "1", "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(8000),
    cache: "no-store",
  });
  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const run = /^matches\/[^/]+\/runs(?:\/[^/]+)?$/.test(path);
    if (run && !data?.detail) {
      if (response.status === 404 && body) {
        const local = ["localhost","127.0.0.1"].includes(location.hostname);
        throw new ApiError(404, "This server does not support Run code." + (local
          ? " After the round, run stop.bat, then start.bat to load the updated API."
          : " Ask the host to update the API."));
      }
      throw new ApiError(response.status, "Test run unavailable (HTTP " + response.status + "). Try again shortly.");
    }
    throw new ApiError(response.status, data?.detail ?? "Could not connect to the lobby.");
  }
  return data as T;
}
