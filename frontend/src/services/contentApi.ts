import type { HomeApiResponse } from "../types/home";
import { mapHomeApiToViewModel } from "../adapters/homeAdapter";
import { fetchJson } from "./apiClient";

export async function getHomeContent() {
  const response = await fetchJson<HomeApiResponse>("/home");
  return mapHomeApiToViewModel(response);
}
