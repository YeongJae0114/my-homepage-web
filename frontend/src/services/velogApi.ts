import { mapVelogPostsToPosts, mapVelogUserToProfile } from "../adapters/velogAdapter";
import type { VelogPostsResponse, VelogUserResponse } from "../types/velog";

const defaultVelogApiUrl = "/velog/graphql";
const defaultVelogUsername = "yjl8628";
const defaultPostLimit = 10;

const postsQuery = `
  query Posts($input: GetPostsInput!) {
    posts(input: $input) {
      id
      title
      short_description
      url_slug
      tags
      released_at
    }
  }
`;

const userQuery = `
  query User($input: GetUserInput!) {
    user(input: $input) {
      id
      username
      profile {
        display_name
        short_bio
        thumbnail
      }
      velog_config {
        title
        logo_image
      }
    }
  }
`;

function getVelogConfig() {
  const username = import.meta.env.VITE_VELOG_USERNAME ?? defaultVelogUsername;
  const limit = Number(import.meta.env.VITE_VELOG_POST_LIMIT ?? defaultPostLimit);
  const endpoint = import.meta.env.VITE_VELOG_API_URL ?? defaultVelogApiUrl;

  return { username, limit, endpoint };
}

/** GET, because velog answers a request that carries another site's Origin header (any browser POST) with an empty body. */
async function requestVelog<T>(query: string, input: object, endpoint: string): Promise<T> {
  const params = new URLSearchParams({ query, variables: JSON.stringify({ input }) });
  const response = await fetch(`${endpoint}?${params}`, { headers: { Accept: "application/json" } });

  if (!response.ok) {
    throw new Error(`Velog API request failed: ${response.status} ${response.statusText}`);
  }

  return response.json() as Promise<T>;
}

export async function getVelogPostsPage(cursor?: string | null) {
  const { username, limit, endpoint } = getVelogConfig();
  const json = await requestVelog<VelogPostsResponse>(postsQuery, { username, limit, cursor }, endpoint);

  if (json.errors?.length) {
    throw new Error(json.errors.map((error) => error.message).join(", "));
  }

  const rawPosts = json.data?.posts ?? [];

  return {
    posts: mapVelogPostsToPosts(rawPosts, username),
    nextCursor: rawPosts.at(-1)?.id ?? null,
    hasMore: rawPosts.length >= limit,
  };
}

export async function getVelogProfile() {
  const { username, endpoint } = getVelogConfig();
  const json = await requestVelog<VelogUserResponse>(userQuery, { username }, endpoint);

  if (json.errors?.length) {
    throw new Error(json.errors.map((error) => error.message).join(", "));
  }

  if (!json.data?.user) {
    throw new Error("Velog user profile is empty");
  }

  return mapVelogUserToProfile(json.data.user);
}
