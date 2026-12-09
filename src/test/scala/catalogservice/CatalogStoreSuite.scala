// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.CatalogFixtures.{assumeCreated, details}
import cats.effect.IO
import cats.effect.std.UUIDGen
import cats.effect.{Clock, Concurrent}
import cats.syntax.all._
import catalogservice.domain.{CatalogId, CatalogStatus, CatalogStatusFilter}
import munit.CatsEffectSuite

import java.util.UUID
import scala.concurrent.duration._

class CatalogStoreSuite extends CatsEffectSuite {

  test("create returns a persisted entity with a generated id") {
    for {
      store <- CatalogStore.inMemory[IO]
      entity <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
    } yield assert(entity.id.toString.nonEmpty)
  }

  test("get returns the persisted entity") {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      found <- store.get(created.id)
    } yield assertEquals(found, Some(created))
  }

  test("get returns None for an unknown id") {
    for {
      store <- CatalogStore.inMemory[IO]
      found <- store.get(CatalogId.fromUuid(UUID.randomUUID()))
    } yield assertEquals(found, None)
  }

  test("create produces distinct ids across calls") {
    for {
      store <- CatalogStore.inMemory[IO]
      first <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      second <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-2"
        )
        .assumeCreated
    } yield assertNotEquals(first.id, second.id)
  }

  test(
    "update returns the updated entity with updatedAt not moving backwards"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      updated <- store.update(
        created.id,
        details("Widget", "A very fine widget", 1999),
        None
      )
    } yield {
      assertEquals(updated.map(_.id), Some(created.id))
      assert(
        updated.exists(!_.updatedAt.isBefore(created.updatedAt)),
        s"expected updatedAt not to move backwards, got: $updated"
      )
    }
  }

  test("update returns None for an unknown id") {
    for {
      store <- CatalogStore.inMemory[IO]
      result <- store.update(
        CatalogId.fromUuid(UUID.randomUUID()),
        details("Widget", "A very fine widget", 1999),
        None
      )
    } yield assertEquals(result, None)
  }

  test(
    "delete removes the entity and returns true, and get then returns None"
  ) {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      deleted <- store.delete(created.id)
      found <- store.get(created.id)
    } yield {
      assert(deleted)
      assertEquals(found, None)
    }
  }

  test("delete returns false for an unknown id") {
    for {
      store <- CatalogStore.inMemory[IO]
      deleted <- store.delete(CatalogId.fromUuid(UUID.randomUUID()))
    } yield assert(!deleted)
  }

  test("list returns an empty list and zero total for an empty store") {
    for {
      store <- CatalogStore.inMemory[IO]
      result <- store.list(CatalogStatusFilter.All, 20, 0)
    } yield assertEquals(result, (Nil, 0L))
  }

  test("list returns entities newest-first") {
    for {
      store <- CatalogStore.inMemory[IO]
      first <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      second <- store
        .create(
          details("Gadget", "A very fine gadget", 2999),
          "sku-gadget-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      third <- store
        .create(
          details("Gizmo", "A very fine gizmo", 3999),
          "sku-gizmo-1"
        )
        .assumeCreated
      result <- store.list(CatalogStatusFilter.All, 20, 0)
    } yield assertEquals(
      result._1.map(_.id),
      List(third.id, second.id, first.id)
    )
  }

  test("list respects limit and offset") {
    for {
      store <- CatalogStore.inMemory[IO]
      first <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      second <- store
        .create(
          details("Gadget", "A very fine gadget", 2999),
          "sku-gadget-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      third <- store
        .create(
          details("Gizmo", "A very fine gizmo", 3999),
          "sku-gizmo-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      fourth <- store
        .create(
          details("Doohickey", "A very fine doohickey", 4999),
          "sku-doohickey-1"
        )
        .assumeCreated
      _ <- IO.sleep(2.millis)
      fifth <- store
        .create(
          details("Thingamajig", "A very fine thingamajig", 5999),
          "sku-thingamajig-1"
        )
        .assumeCreated
      result <- store.list(CatalogStatusFilter.All, 2, 1)
    } yield assertEquals(result._1.map(_.id), List(fourth.id, third.id))
  }

  test("list returns the correct total count regardless of page size") {
    for {
      store <- CatalogStore.inMemory[IO]
      _ <- store
        .create(
          details("Widget", "A very fine widget", 1999),
          "sku-widget-1"
        )
        .assumeCreated
      _ <- store
        .create(
          details("Gadget", "A very fine gadget", 2999),
          "sku-gadget-1"
        )
        .assumeCreated
      _ <- store
        .create(
          details("Gizmo", "A very fine gizmo", 3999),
          "sku-gizmo-1"
        )
        .assumeCreated
      _ <- store
        .create(
          details("Doohickey", "A very fine doohickey", 4999),
          "sku-doohickey-1"
        )
        .assumeCreated
      _ <- store
        .create(
          details("Thingamajig", "A very fine thingamajig", 5999),
          "sku-thingamajig-1"
        )
        .assumeCreated
      result <- store.list(CatalogStatusFilter.All, 2, 0)
    } yield {
      assertEquals(result._1.size, 2)
      assertEquals(result._2, 5L)
    }
  }

  test(
    "list pages through tied createdAt rows by id, newest first, with no repeats"
  ) {
    // A frozen clock, so every create ties.
    val frozen: Clock[IO] = new Clock[IO] {
      def applicative = IO.asyncForIO
      def monotonic = IO.pure(1.second)
      def realTime = IO.pure(1.second)
    }
    locally(
      for {
        store <- CatalogStore.inMemory[IO](using
          Concurrent[IO],
          frozen,
          UUIDGen[IO]
        )
        created <- (1 to 5).toList.traverse(n =>
          store.create(details(s"Item $n", "", n), s"sku-$n").assumeCreated
        )
        pages <- (0 until 5).toList.traverse(offset =>
          store.list(CatalogStatusFilter.All, 1, offset)
        )
      } yield {
        assertEquals(created.map(_.createdAt).distinct.size, 1)
        assertEquals(
          pages.flatMap(_._1).map(c => CatalogId.render(c.id)),
          created.map(c => CatalogId.render(c.id)).sorted.reverse
        )
      }
    )
  }

  test("create and get round-trip long description and image") {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(CatalogFixtures.withCopyAndImage, "sku-widget-1")
        .assumeCreated
      found <- store.get(created.id)
    } yield {
      val expected = CatalogFixtures.withCopyAndImage
      assertEquals(found.map(_.longDescription), Some(expected.longDescription))
      assertEquals(found.map(_.image), Some(expected.image))
    }
  }

  test("update with no copy or image clears them (full replace)") {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(CatalogFixtures.withCopyAndImage, "sku-widget-1")
        .assumeCreated
      updated <- store.update(
        created.id,
        details("Widget", "Plain", 1999),
        None
      )
      found <- store.get(created.id)
    } yield {
      assertEquals(
        updated.map(c => (c.longDescription, c.image)),
        Some((None, None))
      )
      assertEquals(
        found.map(c => (c.longDescription, c.image)),
        Some((None, None))
      )
    }
  }

  test("list returns long description and image") {
    for {
      store <- CatalogStore.inMemory[IO]
      _ <- store
        .create(CatalogFixtures.withCopyAndImage, "sku-widget-1")
        .assumeCreated
      page <- store.list(CatalogStatusFilter.All, 20, 0)
    } yield assertEquals(
      page._1.map(c => (c.longDescription, c.image)),
      List(
        (
          CatalogFixtures.withCopyAndImage.longDescription,
          CatalogFixtures.withCopyAndImage.image
        )
      )
    )
  }

  test("create rejects a duplicate SKU and stores nothing new") {
    for {
      store <- CatalogStore.inMemory[IO]
      _ <- store.create(details("Widget", "", 1999), "sku-dup-1").assumeCreated
      second <- store.create(details("Gadget", "", 2999), "sku-dup-1")
      (_, total) <- store.list(CatalogStatusFilter.All, 100, 0)
    } yield {
      assertEquals(
        second,
        Left(catalogservice.domain.SkuAlreadyExists("sku-dup-1"))
      )
      assertEquals(total, 1L)
    }
  }

  // gluon ADM-15: status

  test("create makes an active entry") {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(details("Widget", "", 1999), "sku-st-1")
        .assumeCreated
    } yield assertEquals(created.status, CatalogStatus.Active)
  }

  test("update sets a given status and keeps it when none is given") {
    for {
      store <- CatalogStore.inMemory[IO]
      created <- store
        .create(details("Widget", "", 1999), "sku-st-1")
        .assumeCreated
      retired <- store.update(
        created.id,
        details("Widget", "", 1999),
        Some(CatalogStatus.Retired)
      )
      edited <- store.update(created.id, details("Widget 2", "", 1999), None)
      restored <- store.update(
        created.id,
        details("Widget 2", "", 1999),
        Some(CatalogStatus.Active)
      )
    } yield {
      assertEquals(retired.map(_.status), Some(CatalogStatus.Retired))
      assertEquals(
        edited.map(c => (c.name, c.status)),
        Some(("Widget 2", CatalogStatus.Retired))
      )
      assertEquals(restored.map(_.status), Some(CatalogStatus.Active))
    }
  }

  test("list filters by status, newest-first, with per-filter totals") {
    for {
      store <- CatalogStore.inMemory[IO]
      a <- store.create(details("A", "", 1), "sku-a").assumeCreated
      _ <- IO.sleep(2.millis)
      b <- store.create(details("B", "", 1), "sku-b").assumeCreated
      _ <- IO.sleep(2.millis)
      c <- store.create(details("C", "", 1), "sku-c").assumeCreated
      _ <- store.update(b.id, details("B", "", 1), Some(CatalogStatus.Retired))
      active <- store.list(
        CatalogStatusFilter.Only(CatalogStatus.Active),
        20,
        0
      )
      retired <- store.list(
        CatalogStatusFilter.Only(CatalogStatus.Retired),
        20,
        0
      )
      all <- store.list(CatalogStatusFilter.All, 20, 0)
      pastEnd <- store.list(
        CatalogStatusFilter.Only(CatalogStatus.Retired),
        20,
        5
      )
    } yield {
      assertEquals(
        active._1.map(_.sku) -> active._2,
        List("sku-c", "sku-a") -> 2L
      )
      assertEquals(retired._1.map(_.sku) -> retired._2, List("sku-b") -> 1L)
      assertEquals(
        all._1.map(_.sku) -> all._2,
        List("sku-c", "sku-b", "sku-a") -> 3L
      )
      assertEquals(pastEnd, (Nil, 1L))
    }
  }

  test("list searches name or SKU, case-insensitively and literally (ADM-18)") {
    CatalogStore.inMemory[IO].flatMap(CatalogSearchScenario.run)
  }
}
