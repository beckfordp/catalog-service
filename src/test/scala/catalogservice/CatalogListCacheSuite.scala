// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.IO
import com.dimafeng.testcontainers.RedisContainer
import com.dimafeng.testcontainers.munit.TestContainerForAll
import munit.CatsEffectSuite
import org.typelevel.log4cats.noop.NoOpLogger

import scala.concurrent.duration._

class CatalogListCacheSuite extends CatsEffectSuite with TestContainerForAll {

  override val containerDef: RedisContainer.Def = RedisContainer.Def()

  private def onePage(sku: String) = List(
    CatalogSummaryResponse(
      id = "catalog-1",
      name = "Widget",
      description = "A very fine widget",
      priceCents = 1999,
      sku = sku,
      imageUrl = Some("https://images.unsplash.com/photo-1?w=800"),
      imageAlt = Some("A widget"),
      createdAt = java.time.Instant.parse("2026-01-01T00:00:00Z"),
      updatedAt = java.time.Instant.parse("2026-01-01T00:00:00Z")
    )
  )

  private def withCache(ttlSeconds: Int)(
      f: CatalogListCache[IO] => IO[Unit]
  ): IO[Unit] =
    withContainers { redis =>
      CatalogListCache
        .resource[IO](
          RedisConfig(uri = redis.redisUri, listTtlSeconds = ttlSeconds),
          NoOpLogger[IO]
        )
        // The container is shared across tests: start each on a fresh
        // generation so earlier tests' pages can't leak in.
        .use(cache => cache.invalidate *> f(cache))
    }

  /** The generation a miss reports - what `set` must be given. */
  private def generationOf(page: CachedPage): Long = page match {
    case CachedPage.Miss(generation) => generation
    case hit                         => fail(s"expected a miss, got $hit")
  }

  test("get is a miss for a limit/offset with nothing cached") {
    withCache(60) { cache =>
      cache.get(20, 0).map(p => assert(p.isInstanceOf[CachedPage.Miss], p))
    }
  }

  test("set under the miss's generation makes the next get a hit") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(20, 0)
        _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-a"), 1L)
        after <- cache.get(20, 0)
      } yield assertEquals(after, CachedPage.Hit(onePage("sku-a"), 1L))
    }
  }

  test("a get with different limit/offset than anything cached is a miss") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(20, 0)
        _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-b"), 1L)
        sameParams <- cache.get(20, 0)
        differentOffset <- cache.get(20, 20)
        differentLimit <- cache.get(5, 0)
      } yield {
        assertEquals(sameParams, CachedPage.Hit(onePage("sku-b"), 1L))
        assert(differentOffset.isInstanceOf[CachedPage.Miss])
        assert(differentLimit.isInstanceOf[CachedPage.Miss])
      }
    }
  }

  test("a cached entry expires after the configured TTL") {
    withCache(1) { cache =>
      for {
        miss <- cache.get(20, 0)
        _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-c"), 1L)
        immediately <- cache.get(20, 0)
        _ <- IO.sleep(2.seconds)
        afterTtl <- cache.get(20, 0)
      } yield {
        assertEquals(immediately, CachedPage.Hit(onePage("sku-c"), 1L))
        assert(afterTtl.isInstanceOf[CachedPage.Miss])
      }
    }
  }

  test("invalidate turns every cached page into a miss") {
    withCache(60) { cache =>
      for {
        miss1 <- cache.get(20, 0)
        _ <- cache.set(generationOf(miss1), 20, 0, onePage("sku-d"), 1L)
        miss2 <- cache.get(5, 5)
        _ <- cache.set(generationOf(miss2), 5, 5, onePage("sku-e"), 1L)
        _ <- cache.invalidate
        first <- cache.get(20, 0)
        second <- cache.get(5, 5)
      } yield {
        assert(first.isInstanceOf[CachedPage.Miss], first)
        assert(second.isInstanceOf[CachedPage.Miss], second)
      }
    }
  }

  test("a set under a generation older than an invalidate is never served") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(20, 0)
        _ <- cache.invalidate // a write lands while the page is being read
        _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-stale"), 1L)
        after <- cache.get(20, 0)
      } yield assert(after.isInstanceOf[CachedPage.Miss], after)
    }
  }

  test("the in-memory cache honours the same generation contract") {
    for {
      cache <- CatalogListCache.inMemory[IO]
      miss <- cache.get(20, 0)
      _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-f"), 1L)
      hit <- cache.get(20, 0)
      _ <- cache.invalidate
      afterInvalidate <- cache.get(20, 0)
      _ <- cache.set(generationOf(miss), 20, 0, onePage("sku-stale"), 1L)
      afterStaleSet <- cache.get(20, 0)
    } yield {
      assertEquals(hit, CachedPage.Hit(onePage("sku-f"), 1L))
      assert(afterInvalidate.isInstanceOf[CachedPage.Miss])
      assert(afterStaleSet.isInstanceOf[CachedPage.Miss])
    }
  }
}
