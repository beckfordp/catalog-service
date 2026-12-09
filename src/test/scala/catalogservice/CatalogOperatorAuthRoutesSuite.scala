// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.CatalogStatusFilter
import cats.effect.IO
import cats.syntax.all._
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityCodec._
import org.http4s.headers.Authorization
import org.http4s.implicits._
import org.http4s.{
  AuthScheme,
  Credentials,
  Header,
  HttpApp,
  Method,
  Request,
  Status,
  Uri
}
import org.typelevel.ci._
import org.typelevel.log4cats.noop.NoOpLogger
import purerest.docs.Docs

/** gluon ADM-16: catalogue writes need the ADR 0024 dev operator token. */
class CatalogOperatorAuthRoutesSuite extends CatsEffectSuite {

  private val auth = OperatorAuth(Some("secret-token"), "dev-operator")
  private val valid = Authorization(
    Credentials.Token(AuthScheme.Bearer, "secret-token")
  )
  private val wrong = Authorization(
    Credentials.Token(AuthScheme.Bearer, "wrong-token")
  )
  private val basic = Header.Raw(ci"Authorization", "Basic secret-token")

  private val unauthorized = ErrorResponse("Invalid operator token")

  private def setup: IO[(CatalogStore[IO], HttpApp[IO])] =
    for {
      store <- CatalogStore.inMemory[IO]
      cache <- CatalogListCache.inMemory[IO]
    } yield (
      store,
      CatalogRoutes.routes[IO](store, NoOpLogger[IO], cache, auth).orNotFound
    )

  private val createBody = CreateCatalogRequest("Widget", "", 100, "sku-auth-1")
  private val updateBody = UpdateCatalogRequest("Renamed", "", 200)

  private def seeded: IO[(CatalogStore[IO], HttpApp[IO], CatalogResponse)] =
    setup.flatMap { case (store, app) =>
      app
        .run(
          Request[IO](Method.POST, uri"/catalogs")
            .withEntity(createBody)
            .putHeaders(valid)
        )
        .flatMap(_.as[CatalogResponse])
        .map(c => (store, app, c))
    }

  /** Every write, against an entry `c`, with the given headers. */
  private def writes(c: CatalogResponse): List[(String, Request[IO])] = {
    val path = Uri.unsafeFromString(s"/catalogs/${c.id}")
    List(
      "POST" -> Request[IO](Method.POST, uri"/catalogs")
        .withEntity(CreateCatalogRequest("Other", "", 1, "sku-auth-2")),
      "PATCH" -> Request[IO](Method.PATCH, path).withEntity(updateBody),
      "PUT" -> Request[IO](Method.PUT, path).withEntity(updateBody),
      "DELETE" -> Request[IO](Method.DELETE, path)
    )
  }

  List(
    "no Authorization header" -> List.empty[Header.ToRaw],
    "a wrong token" -> List[Header.ToRaw](wrong),
    "a non-Bearer scheme" -> List[Header.ToRaw](basic)
  ).foreach { case (label, headers) =>
    test(s"every write with $label is 401 and changes nothing") {
      for {
        (store, app, c) <- seeded
        results <- writes(c).traverse { case (name, req) =>
          app
            .run(req.putHeaders(headers*))
            .flatMap(r => r.as[ErrorResponse].map(e => (name, r.status, e)))
        }
        (entries, total) <- store.list(CatalogStatusFilter.All, 100, 0)
      } yield {
        results.foreach { case (name, status, error) =>
          assertEquals(status, Status.Unauthorized, name)
          assertEquals(error, unauthorized, name)
        }
        assertEquals(entries.map(_.name), List("Widget"))
        assertEquals(total, 1L)
      }
    }
  }

  test("every write with the token succeeds") {
    for {
      (_, app, c) <- seeded
      statuses <- writes(c).traverse { case (name, req) =>
        app.run(req.putHeaders(valid)).map(r => name -> r.status)
      }
    } yield assertEquals(
      statuses,
      List(
        "POST" -> Status.Created,
        "PATCH" -> Status.Ok,
        "PUT" -> Status.Ok,
        "DELETE" -> Status.NoContent
      )
    )
  }

  test("401 comes before 400 (invalid body) and 404 (unknown id)") {
    for {
      (_, app) <- setup
      badBody <- app.run(
        Request[IO](Method.POST, uri"/catalogs")
          .withEntity(CreateCatalogRequest("", "", -1, ""))
      )
      unknown <- app.run(
        Request[IO](
          Method.DELETE,
          Uri.unsafeFromString(s"/catalogs/${java.util.UUID.randomUUID()}")
        )
      )
    } yield {
      assertEquals(badBody.status, Status.Unauthorized)
      assertEquals(unknown.status, Status.Unauthorized)
    }
  }

  test("reads need no token") {
    for {
      (_, app, c) <- seeded
      list <- app.run(Request[IO](Method.GET, uri"/catalogs"))
      one <- app.run(
        Request[IO](Method.GET, Uri.unsafeFromString(s"/catalogs/${c.id}"))
      )
    } yield {
      assertEquals(list.status, Status.Ok)
      assertEquals(one.status, Status.Ok)
    }
  }

  test("with no token configured every write is rejected") {
    for {
      store <- CatalogStore.inMemory[IO]
      app = CatalogRoutes
        .routes[IO](
          store,
          NoOpLogger[IO],
          CatalogFixtures.noOpListCache,
          OperatorAuth.disabled
        )
        .orNotFound
      r <- app.run(
        Request[IO](Method.POST, uri"/catalogs")
          .withEntity(createBody)
          .putHeaders(
            Authorization(
              Credentials.Token(AuthScheme.Bearer, "dev-operator-token")
            )
          )
      )
    } yield assertEquals(r.status, Status.Unauthorized)
  }

  test("docs describe the Authorization header and the 401") {
    for {
      store <- CatalogStore.inMemory[IO]
      logger = NoOpLogger[IO]
      cache = CatalogFixtures.noOpListCache
      routes = Docs.routes[IO](
        "Catalog Service",
        "1.0",
        List(
          CatalogRoutes.serverEndpoint[IO](store, logger, cache, auth),
          CatalogRoutes
            .deleteCatalogServerEndpoint[IO](store, logger, cache, auth)
        )
      )
      docs <- routes.orNotFound
        .run(Request[IO](Method.GET, uri"/docs/docs.yaml"))
        .flatMap(_.bodyText.compile.string)
        .map(_.replaceAll("\\s+", " "))
    } yield {
      assert(
        clue(docs).contains(
          "`Bearer <operator token>` — the dev-only operator token (ADR 0024), not production auth."
        )
      )
      assert(
        docs.contains(
          "The operator token is absent, malformed or does not match."
        )
      )
      assert(docs.contains("Invalid operator token"))
      assert(
        docs.contains(
          "Needs the operator token; checked before anything else (401, then 400/404/409)."
        )
      )
    }
  }
}
