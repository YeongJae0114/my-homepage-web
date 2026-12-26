import { BlogPreview } from "../components/sections/BlogPreview";
import { useVelogBlogData } from "../hooks/useVelogBlogData";

export function BlogPage() {
  const { posts, profile, isLoading, isLoadingMore, hasMore, error, loadMore } = useVelogBlogData();

  return (
    <>
      <BlogPreview
        posts={posts}
        profile={profile}
        isLoading={isLoading}
        isLoadingMore={isLoadingMore}
        hasMore={hasMore}
        error={error}
        onLoadMore={loadMore}
      />
    </>
  );
}
