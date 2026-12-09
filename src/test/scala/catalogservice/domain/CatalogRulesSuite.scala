// SPDX-License-Identifier: MIT

package catalogservice.domain

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class CatalogRulesSuite extends ScalaCheckSuite {

  test("details accepts a named, non-negatively priced catalog") {
    assertEquals(
      CatalogRules.details("Widget", "A very fine widget", 0, None, None, None),
      Right(CatalogDetails("Widget", "A very fine widget", 0, None, None))
    )
  }

  test("details rejects a blank name") {
    assertEquals(
      CatalogRules.details("  ", "A very fine widget", 1999, None, None, None),
      Left(InvalidCatalog("name must not be blank"))
    )
  }

  test("details rejects a negative price") {
    assertEquals(
      CatalogRules
        .details("Widget", "A very fine widget", -1, None, None, None),
      Left(InvalidCatalog("priceCents must be at least 0, got -1"))
    )
  }

  test("newCatalog rejects a blank sku") {
    assertEquals(
      CatalogRules.newCatalog(
        "Widget",
        "A very fine widget",
        1999,
        "",
        None,
        None,
        None
      ),
      Left(InvalidCatalog("sku must not be blank"))
    )
  }

  test("newCatalog accepts valid fields") {
    assertEquals(
      CatalogRules
        .newCatalog("Widget", "", 1999, "sku-widget-1", None, None, None),
      Right(
        NewCatalog(
          CatalogDetails("Widget", "", 1999, None, None),
          "sku-widget-1"
        )
      )
    )
  }

  private val validUrl = "https://images.unsplash.com/photo-1?w=800"
  private val validAlt = "A steel diver's watch on a dark background"

  test("image accepts no url and no alt") {
    assertEquals(CatalogRules.image(None, None), Right(None))
  }

  test("image accepts an https url with alt text") {
    assertEquals(
      CatalogRules.image(Some(validUrl), Some(validAlt)),
      Right(Some(Image(validUrl, validAlt)))
    )
  }

  test("image rejects alt text without a url") {
    assertEquals(
      CatalogRules.image(None, Some(validAlt)),
      Left(InvalidCatalog("imageAlt requires imageUrl"))
    )
  }

  List(
    "http://images.unsplash.com/photo-1",
    "/photo-1.jpg",
    "photo-1.jpg",
    "https://",
    "https:photo-1",
    "https://exa mple.com/photo-1"
  ).foreach { url =>
    test(s"image rejects a url that is not absolute https: '$url'") {
      assertEquals(
        CatalogRules.image(Some(url), Some(validAlt)),
        Left(InvalidCatalog("imageUrl must be an absolute https URL"))
      )
    }
  }

  private def urlOfLength(n: Int): String = {
    val prefix = "https://example.com/"
    prefix + "a" * (n - prefix.length)
  }

  test("image accepts a url of exactly 2048 characters") {
    val url = urlOfLength(2048)
    assertEquals(
      CatalogRules.image(Some(url), Some(validAlt)),
      Right(Some(Image(url, validAlt)))
    )
  }

  test("image rejects a url longer than 2048 characters") {
    assertEquals(
      CatalogRules.image(Some(urlOfLength(2049)), Some(validAlt)),
      Left(InvalidCatalog("imageUrl must be at most 2048 characters, got 2049"))
    )
  }

  test("image rejects a url without alt text") {
    assertEquals(
      CatalogRules.image(Some(validUrl), None),
      Left(InvalidCatalog("imageAlt must not be blank when imageUrl is set"))
    )
  }

  test("image rejects a url with blank alt text") {
    assertEquals(
      CatalogRules.image(Some(validUrl), Some("   ")),
      Left(InvalidCatalog("imageAlt must not be blank when imageUrl is set"))
    )
  }

  test("image accepts alt text of exactly 300 characters") {
    val alt = "a" * 300
    assertEquals(
      CatalogRules.image(Some(validUrl), Some(alt)),
      Right(Some(Image(validUrl, alt)))
    )
  }

  test("image rejects alt text longer than 300 characters") {
    assertEquals(
      CatalogRules.image(Some(validUrl), Some("a" * 301)),
      Left(InvalidCatalog("imageAlt must be at most 300 characters, got 301"))
    )
  }

  test("details carries an uncapped long description, empty included") {
    List("", "x" * 10000).foreach { long =>
      assertEquals(
        CatalogRules
          .details("Widget", "", 1999, Some(long), None, None)
          .map(_.longDescription),
        Right(Some(long))
      )
    }
  }

  test("details carries a valid image") {
    assertEquals(
      CatalogRules
        .details("Widget", "", 1999, None, Some(validUrl), Some(validAlt))
        .map(_.image),
      Right(Some(Image(validUrl, validAlt)))
    )
  }

  test("details surfaces image errors") {
    assertEquals(
      CatalogRules.details("Widget", "", 1999, None, None, Some(validAlt)),
      Left(InvalidCatalog("imageAlt requires imageUrl"))
    )
  }

  test("newCatalog carries copy and image through") {
    assertEquals(
      CatalogRules
        .newCatalog(
          "Widget",
          "",
          1999,
          "sku-widget-1",
          Some("Long"),
          Some(validUrl),
          Some(validAlt)
        )
        .map(_.details),
      Right(
        CatalogDetails(
          "Widget",
          "",
          1999,
          Some("Long"),
          Some(Image(validUrl, validAlt))
        )
      )
    )
  }

  property("a price is accepted exactly when it is at least 0") {
    forAll(Gen.choose(Int.MinValue, Int.MaxValue)) { price =>
      assertEquals(
        CatalogRules.details("Widget", "", price, None, None, None).isRight,
        price >= 0
      )
    }
  }
}
