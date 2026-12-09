// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.IO
import catalogservice.domain.{CatalogStatus, CatalogStatusFilter}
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
      status = "active",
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
      cache
        .get(active, 20, 0)
        .map(p => assert(p.isInstanceOf[CachedPage.Miss], p))
    }
  }

  test("set under the miss's generation makes the next get a hit") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(active, 20, 0)
        _ <- cache.set(generationOf(miss), active, 20, 0, onePage("sku-a"), 1L)
        after <- cache.get(active, 20, 0)
      } yield assertEquals(after, CachedPage.Hit(onePage("sku-a"), 1L))
    }
  }

  test("a get with different limit/offset than anything cached is a miss") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(active, 20, 0)
        _ <- cache.set(generationOf(miss), active, 20, 0, onePage("sku-b"), 1L)
        sameParams <- cache.get(active, 20, 0)
        differentOffset <- cache.get(active, 20, 20)
        differentLimit <- cache.get(active, 5, 0)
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
        miss <- cache.get(active, 20, 0)
        _ <- cache.set(generationOf(miss), active, 20, 0, onePage("sku-c"), 1L)
        immediately <- cache.get(active, 20, 0)
        _ <- IO.sleep(2.seconds)
        afterTtl <- cache.get(active, 20, 0)
      } yield {
        assertEquals(immediately, CachedPage.Hit(onePage("sku-c"), 1L))
        assert(afterTtl.isInstanceOf[CachedPage.Miss])
      }
    }
  }

  test("invalidate turns every cached page into a miss") {
    withCache(60) { cache =>
      for {
        miss1 <- cache.get(active, 20, 0)
        _ <- cache.set(generationOf(miss1), active, 20, 0, onePage("sku-d"), 1L)
        miss2 <- cache.get(active, 5, 5)
        _ <- cache.set(generationOf(miss2), active, 5, 5, onePage("sku-e"), 1L)
        _ <- cache.invalidate
        first <- cache.get(active, 20, 0)
        second <- cache.get(active, 5, 5)
      } yield {
        assert(first.isInstanceOf[CachedPage.Miss], first)
        assert(second.isInstanceOf[CachedPage.Miss], second)
      }
    }
  }

  test("a set under a generation older than an invalidate is never served") {
    withCache(60) { cache =>
      for {
        miss <- cache.get(active, 20, 0)
        _ <- cache.invalidate // a write lands while the page is being read
        _ <- cache.set(
          generationOf(miss),
          active,
          20,
          0,
          onePage("sku-stale"),
          1L
        )
        after <- cache.get(active, 20, 0)
      } yield assert(after.isInstanceOf[CachedPage.Miss], after)
    }
  }

  test("the in-memory cache honours the same generation contract") {
    for {
      cache <- CatalogListCache.inMemory[IO]
      miss <- cache.get(active, 20, 0)
      _ <- cache.set(generationOf(miss), active, 20, 0, onePage("sku-f"), 1L)
      hit <- cache.get(active, 20, 0)
      _ <- cache.invalidate
      afterInvalidate <- cache.get(active, 20, 0)
      _ <- cache.set(
        generationOf(miss),
        active,
        20,
        0,
        onePage("sku-stale"),
        1L
      )
      afterStaleSet <- cache.get(active, 20, 0)
    } yield {
      assertEquals(hit, CachedPage.Hit(onePage("sku-f"), 1L))
      assert(afterInvalidate.isInstanceOf[CachedPage.Miss])
      assert(afterStaleSet.isInstanceOf[CachedPage.Miss])
    }
  }

  // gluon ADM-15: the status filter is part of the key

  private val active = CatalogStatusFilter.Only(CatalogStatus.Active)
  private val retired = CatalogStatusFilter.Only(CatalogStatus.Retired)

  private def assertCachedPerFilter(cache: CatalogListCache[IO]): IO[Unit] =
    for {
      miss <- cache.get(active, 20, 0)
      _ <- cache.set(generationOf(miss), active, 20, 0, onePage("sku-g"), 1L)
      sameFilter <- cache.get(active, 20, 0)
      otherFilter <- cache.get(retired, 20, 0)
      all <- cache.get(CatalogStatusFilter.All, 20, 0)
      _ <- cache.invalidate
      afterInvalidate <- cache.get(active, 20, 0)
    } yield {
      assertEquals(sameFilter, CachedPage.Hit(onePage("sku-g"), 1L))
      assert(otherFilter.isInstanceOf[CachedPage.Miss], otherFilter)
      assert(all.isInstanceOf[CachedPage.Miss], all)
      assert(afterInvalidate.isInstanceOf[CachedPage.Miss], afterInvalidate)
    }

  test("pages are cached per status filter; invalidate clears every filter") {
    withCache(60)(assertCachedPerFilter)
  }

  test("in-memory: pages are cached per status filter too") {
    CatalogListCache.inMemory[IO].flatMap(assertCachedPerFilter)
  }
}
