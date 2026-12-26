import { useCallback, useEffect, useState } from "react";
import { getVelogPostsPage, getVelogProfile } from "../services/velogApi";
import type { Post } from "../types/content";
import type { VelogBlogProfile } from "../types/velog";

type VelogBlogDataState = {
  posts: Post[];
  profile: VelogBlogProfile | null;
  isLoading: boolean;
  isLoadingMore: boolean;
  hasMore: boolean;
  error: string | null;
  loadMore: () => Promise<void>;
};

export function useVelogBlogData(): VelogBlogDataState {
  const [posts, setPosts] = useState<Post[]>([]);
  const [profile, setProfile] = useState<VelogBlogProfile | null>(null);
  const [cursor, setCursor] = useState<string | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [isLoading, setIsLoading] = useState(true);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let isMounted = true;

    async function loadInitialData() {
      try {
        const [profileResult, postsResult] = await Promise.all([getVelogProfile().catch(() => null), getVelogPostsPage()]);

        if (!isMounted) {
          return;
        }

        setProfile(profileResult);
        setPosts(postsResult.posts);
        setCursor(postsResult.nextCursor);
        setHasMore(postsResult.hasMore);
        setError(null);
      } catch (unknownError) {
        if (!isMounted) {
          return;
        }

        setError(unknownError instanceof Error ? unknownError.message : "Unknown Velog API error");
      } finally {
        if (isMounted) {
          setIsLoading(false);
        }
      }
    }

    loadInitialData();

    return () => {
      isMounted = false;
    };
  }, []);

  const loadMore = useCallback(async () => {
    if (!cursor || isLoadingMore || !hasMore) {
      return;
    }

    setIsLoadingMore(true);

    try {
      const result = await getVelogPostsPage(cursor);

      setPosts((current) => [...current, ...result.posts]);
      setCursor(result.nextCursor);
      setHasMore(result.hasMore);
      setError(null);
    } catch (unknownError) {
      setError(unknownError instanceof Error ? unknownError.message : "Unknown Velog pagination error");
    } finally {
      setIsLoadingMore(false);
    }
  }, [cursor, hasMore, isLoadingMore]);

  return {
    posts,
    profile,
    isLoading,
    isLoadingMore,
    hasMore,
    error,
    loadMore,
  };
}
