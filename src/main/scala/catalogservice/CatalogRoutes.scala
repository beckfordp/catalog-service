// SPDX-License-Identifier: MIT

package catalogservice

import cats.{Monad, MonadThrow}
import cats.effect.Async
import cats.syntax.all._
import io.circe.Codec
import catalogservice.domain.{
  Catalog,
  CatalogStatus,
  CatalogStatusFilter,
  CatalogId,
  CatalogNotFound,
  CatalogRules,
  InvalidCatalog,
  InvalidPagination,
  InvalidStatusFilter,
  InvalidSearch,
  CatalogSearch,
  Page,
  SkuAlreadyExists
}
import io.circe.generic.semiauto.deriveCodec
import org.http4s.HttpRoutes
import org.typelevel.log4cats.StructuredLogger
import sttp.model.StatusCode
import sttp.tapir._
import sttp.tapir.Schema.annotations.{description, encodedExample}
import sttp.tapir.generic.auto._
import sttp.tapir.json.circe._
import sttp.tapir.server.ServerEndpoint
import sttp.tapir.server.http4s.Http4sServerInterpreter

@description("A new catalog entry.")
final case class CreateCatalogRequest(
    @description("Product name.") @encodedExample("Rolex Submariner")
    name: String,
    @description("What the product is.")
    @encodedExample("Iconic diver's watch, 41mm stainless steel case")
    description: String,
    @description("Price in cents, at least 0.") @encodedExample(950000)
    priceCents: Int,
    @description("Stock-keeping unit.")
    @encodedExample("watch-rolex-submariner")
    sku: String,
    @description(
      "Paragraph for the storefront product overlay. Optional, uncapped; omitted on update clears it."
    )
    @encodedExample(
      "Launched in 1953, the Submariner set the standard for dive watches."
    )
    longDescription: Option[String] = None,
    @description(
      "Product image: absolute https URL, at most 2048 characters. Requires `imageAlt`; omitted on update clears it."
    )
    @encodedExample(
      "https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"
    )
    imageUrl: Option[String] = None,
    @description(
      "Image alt text, non-blank, at most 300 characters. Required with `imageUrl`, rejected without it."
    )
    @encodedExample("Rolex Submariner on a dark background")
    imageAlt: Option[String] = None
)

object CreateCatalogRequest {
  implicit val codec: Codec[CreateCatalogRequest] = deriveCodec
}

@description("Fields to update; `sku` is immutable.")
final case class UpdateCatalogRequest(
    @description("Product name.") @encodedExample("Rolex Submariner")
    name: String,
    @description("What the product is.")
    @encodedExample("Iconic diver's watch, 41mm stainless steel case")
    description: String,
    @description("Price in cents, at least 0.") @encodedExample(950000)
    priceCents: Int,
    @description(
      "Paragraph for the storefront product overlay. Optional, uncapped; omitted on update clears it."
    )
    @encodedExample(
      "Launched in 1953, the Submariner set the standard for dive watches."
    )
    longDescription: Option[String] = None,
    @description(
      "Product image: absolute https URL, at most 2048 characters. Requires `imageAlt`; omitted on update clears it."
    )
    @encodedExample(
      "https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"
    )
    imageUrl: Option[String] = None,
    @description(
      "Image alt text, non-blank, at most 300 characters. Required with `imageUrl`, rejected without it."
    )
    @encodedExample("Rolex Submariner on a dark background")
    imageAlt: Option[String] = None,
    @description(
      "`active` or `retired`. Omitted leaves the status unchanged (unlike the other optional fields), so a copy edit never un-retires a product."
    )
    @encodedExample("retired")
    status: Option[String] = None
)

object UpdateCatalogRequest {
  implicit val codec: Codec[UpdateCatalogRequest] = deriveCodec
}

@description("A catalog entry as stored.")
final case class CatalogResponse(
    @description("Catalog id (UUID).")
    @encodedExample("3f2b8c1e-7a4d-4e9b-9c2a-1d5e6f7a8b90")
    id: String,
    @description("Product name.") @encodedExample("Rolex Submariner")
    name: String,
    @description("Short card tagline.")
    @encodedExample("Iconic diver's watch, 41mm stainless steel case")
    description: String,
    @description("Price in cents.") @encodedExample(950000)
    priceCents: Int,
    @description("Stock-keeping unit.")
    @encodedExample("watch-rolex-submariner")
    sku: String,
    @description("Paragraph for the storefront product overlay, if any.")
    @encodedExample(
      "Launched in 1953, the Submariner set the standard for dive watches."
    )
    longDescription: Option[String],
    @description("Product image URL (absolute https), if any.")
    @encodedExample(
      "https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"
    )
    imageUrl: Option[String],
    @description("Image alt text; present exactly when `imageUrl` is.")
    @encodedExample("Rolex Submariner on a dark background")
    imageAlt: Option[String],
    @description(
      "`active` (on sale) or `retired` (hidden from the default list, still readable by id)."
    )
    @encodedExample("active")
    status: String,
    @description("When the entry was created (UTC).")
    @encodedExample("2026-11-01T09:30:00Z")
    createdAt: java.time.Instant,
    @description("When the entry last changed (UTC).")
    @encodedExample("2026-11-01T09:45:00Z")
    updatedAt: java.time.Instant
)

object CatalogResponse {
  implicit val codec: Codec[CatalogResponse] = deriveCodec

  def apply(entity: Catalog): CatalogResponse =
    CatalogResponse(
      CatalogId.render(entity.id),
      entity.name,
      entity.description,
      entity.priceCents,
      entity.sku,
      entity.longDescription,
      entity.image.map(_.url),
      entity.image.map(_.alt),
      entity.status.wire,
      entity.createdAt,
      entity.updatedAt
    )
}

@description(
  "A catalog entry as listed: card fields only, no `longDescription` (read it from `GET /catalogs/{id}`)."
)
final case class CatalogSummaryResponse(
    @description("Catalog id (UUID).")
    @encodedExample("3f2b8c1e-7a4d-4e9b-9c2a-1d5e6f7a8b90")
    id: String,
    @description("Product name.") @encodedExample("Rolex Submariner")
    name: String,
    @description("Short card tagline.")
    @encodedExample("Iconic diver's watch, 41mm stainless steel case")
    description: String,
    @description("Price in cents.") @encodedExample(950000)
    priceCents: Int,
    @description("Stock-keeping unit.")
    @encodedExample("watch-rolex-submariner")
    sku: String,
    @description("Product image URL (absolute https), if any.")
    @encodedExample(
      "https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"
    )
    imageUrl: Option[String],
    @description("Image alt text; present exactly when `imageUrl` is.")
    @encodedExample("Rolex Submariner on a dark background")
    imageAlt: Option[String],
    @description(
      "`active` (on sale) or `retired` (hidden from the default list, still readable by id)."
    )
    @encodedExample("active")
    status: String,
    @description("When the entry was created (UTC).")
    @encodedExample("2026-11-01T09:30:00Z")
    createdAt: java.time.Instant,
    @description("When the entry last changed (UTC).")
    @encodedExample("2026-11-01T09:45:00Z")
    updatedAt: java.time.Instant
)

object CatalogSummaryResponse {
  implicit val codec: Codec[CatalogSummaryResponse] = deriveCodec

  def apply(entity: Catalog): CatalogSummaryResponse =
    CatalogSummaryResponse(
      CatalogId.render(entity.id),
      entity.name,
      entity.description,
      entity.priceCents,
      entity.sku,
      entity.image.map(_.url),
      entity.image.map(_.alt),
      entity.status.wire,
      entity.createdAt,
      entity.updatedAt
    )
}

@description("Error body.")
final case class ErrorResponse(
    @description("Human-readable reason.")
    @encodedExample("Catalog not found")
    error: String
)

object ErrorResponse {
  implicit val codec: Codec[ErrorResponse] = deriveCodec
}

object CatalogRoutes {

  // REST docs convention (purerest README "Documenting endpoints"): every
  // endpoint, parameter, DTO field and error is described, and
  // CatalogDocsSuite asserts Docs.undocumented finds no gaps.
  private val tag = "catalogs"

  // Each fixed error's body, shared by its documented example and its real
  // mapping.
  private val notFoundBody = ErrorResponse("Catalog not found")
  private val invalidPaginationBody =
    ErrorResponse("Invalid pagination parameters")
  private val invalidSearchBody =
    ErrorResponse(CatalogSearch.invalidMessage)

  private val invalidStatusFilterBody =
    ErrorResponse(CatalogStatusFilter.invalidMessage)

  private val exampleCreateRequest = CreateCatalogRequest(
    "Rolex Submariner",
    "Iconic diver's watch, 41mm stainless steel case",
    950000,
    "watch-rolex-submariner",
    Some("Launched in 1953, the Submariner set the standard for dive watches."),
    Some("https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"),
    Some("Rolex Submariner on a dark background")
  )

  private val exampleUpdateRequest = UpdateCatalogRequest(
    exampleCreateRequest.name,
    exampleCreateRequest.description,
    exampleCreateRequest.priceCents,
    exampleCreateRequest.longDescription,
    exampleCreateRequest.imageUrl,
    exampleCreateRequest.imageAlt,
    Some(CatalogStatus.Retired.wire)
  )

  private val exampleCatalog = CatalogResponse(
    "3f2b8c1e-7a4d-4e9b-9c2a-1d5e6f7a8b90",
    exampleCreateRequest.name,
    exampleCreateRequest.description,
    exampleCreateRequest.priceCents,
    exampleCreateRequest.sku,
    exampleCreateRequest.longDescription,
    exampleCreateRequest.imageUrl,
    exampleCreateRequest.imageAlt,
    CatalogStatus.Active.wire,
    java.time.Instant.parse("2026-11-01T09:30:00Z"),
    java.time.Instant.parse("2026-11-01T09:45:00Z")
  )

  private val exampleSummary = CatalogSummaryResponse(
    exampleCatalog.id,
    exampleCatalog.name,
    exampleCatalog.description,
    exampleCatalog.priceCents,
    exampleCatalog.sku,
    exampleCatalog.imageUrl,
    exampleCatalog.imageAlt,
    exampleCatalog.status,
    exampleCatalog.createdAt,
    exampleCatalog.updatedAt
  )

  private val idPath: EndpointInput.PathCapture[CatalogId] =
    path[CatalogId]("id")
      .description("Catalog id (UUID). A malformed id returns 400.")
      .example(
        CatalogId.fromUuid(
          java.util.UUID.fromString("3f2b8c1e-7a4d-4e9b-9c2a-1d5e6f7a8b90")
        )
      )

  private def errorBody(
      what: String,
      example: ErrorResponse
  ): EndpointIO.Body[String, ErrorResponse] =
    jsonBody[ErrorResponse].description(what).example(example)

  private val invalidCatalogVariant
      : EndpointOutput.OneOfVariant[InvalidCatalog] =
    oneOfVariant(
      statusCode(StatusCode.BadRequest)
        .and(
          errorBody(
            "The body breaks a catalog rule: blank `name`/`sku`, `priceCents` < 0, or a bad image — not an absolute https `imageUrl` (max 2048), `imageUrl` without non-blank `imageAlt` (max 300), or `imageAlt` without `imageUrl`; on update, a `status` other than `active`/`retired`.",
            ErrorResponse(CatalogRules.negativePriceMessage(-1))
          )
        )
        .map(e => InvalidCatalog(e.error))(e => ErrorResponse(e.reason))
    )

  /** Message for a duplicate SKU; shared by the 409 example and mapping. */
  private def skuExistsMessage(sku: String): String =
    s"sku already exists: $sku"

  private val skuExistsVariant: EndpointOutput.OneOfVariant[SkuAlreadyExists] =
    oneOfVariant(
      statusCode(StatusCode.Conflict)
        .and(
          errorBody(
            "Another catalog entry already has this `sku`.",
            ErrorResponse(skuExistsMessage(exampleCreateRequest.sku))
          )
        )
        .map(e => SkuAlreadyExists(e.error.stripPrefix(skuExistsMessage(""))))(
          e => ErrorResponse(skuExistsMessage(e.sku))
        )
    )

  /** Writes need the ADR 0024 dev operator token (gluon ADM-16). */
  private val authorizationHeader: EndpointInput[Option[String]] =
    header[Option[String]]("Authorization")
      .description(
        "`Bearer <operator token>` — the dev-only operator token (ADR 0024), not production auth."
      )
      .example(Some("Bearer dev-operator-token"))

  private val unauthorizedBody = ErrorResponse("Invalid operator token")

  private val unauthorizedVariant
      : EndpointOutput.OneOfVariant[OperatorUnauthorized.type] =
    oneOfVariant(
      statusCode(StatusCode.Unauthorized)
        .and(
          errorBody(
            "The operator token is absent, malformed or does not match.",
            unauthorizedBody
          )
        )
        .map[OperatorUnauthorized.type](_ => OperatorUnauthorized)(_ =>
          unauthorizedBody
        )
    )

  /** POST: no operator token (401), a body breaking `CatalogRules` (400) or a
    * duplicate SKU (409).
    */
  private type CreateError =
    OperatorUnauthorized.type | InvalidCatalog | SkuAlreadyExists

  private val createCatalogEndpoint: PublicEndpoint[
    (Option[String], CreateCatalogRequest),
    CreateError,
    CatalogResponse,
    Any
  ] =
    endpoint.post
      .in("catalogs")
      .in(authorizationHeader)
      .in(jsonBody[CreateCatalogRequest].example(exampleCreateRequest))
      .out(statusCode(StatusCode.Created))
      .out(jsonBody[CatalogResponse].example(exampleCatalog))
      .errorOut(
        oneOf[CreateError](
          unauthorizedVariant,
          invalidCatalogVariant,
          skuExistsVariant
        )
      )
      .summary("Create a catalog entry")
      .description(
        "Adds a product, optionally with overlay copy (`longDescription`) and an image (`imageUrl` + `imageAlt`). Rule breaks → 400; a `sku` already in use → 409 (unique index), so repeating the same body is rejected rather than duplicated. Invalidates cached list pages. Needs the operator token; checked before anything else (401, then 400/404/409)."
      )
      .tag(tag)

  private val notFoundVariant
      : EndpointOutput.OneOfVariant[CatalogNotFound.type] =
    oneOfVariant(
      statusCode(StatusCode.NotFound)
        .and(errorBody("No catalog with this id.", notFoundBody))
        .map[CatalogNotFound.type](_ => CatalogNotFound)(_ => notFoundBody)
    )

  private val notFoundOutput: EndpointOutput[CatalogNotFound.type] =
    oneOf[CatalogNotFound.type](notFoundVariant)

  /** PATCH/PUT: no operator token (401), a body breaking `CatalogRules` (400)
    * or an unknown id (404).
    */
  private type UpdateError =
    OperatorUnauthorized.type | InvalidCatalog | CatalogNotFound.type

  private val updateErrorOutput: EndpointOutput[UpdateError] =
    oneOf[UpdateError](
      unauthorizedVariant,
      invalidCatalogVariant,
      notFoundVariant
    )

  /** DELETE: no operator token (401) or an unknown id (404). */
  private type DeleteError = OperatorUnauthorized.type | CatalogNotFound.type

  private val getCatalogEndpoint: PublicEndpoint[
    CatalogId,
    CatalogNotFound.type,
    CatalogResponse,
    Any
  ] =
    endpoint.get
      .in("catalogs" / idPath)
      .out(jsonBody[CatalogResponse].example(exampleCatalog))
      .errorOut(notFoundOutput)
      .summary("Get a catalog entry")
      .description(
        "Read from Postgres (not cached). Returns retired entries too (orders and carts keep resolving their SKUs). 404 unknown id; 400 malformed id (tapir decode failure)."
      )
      .tag(tag)

  private val updateCatalogEndpoint: PublicEndpoint[
    (CatalogId, Option[String], UpdateCatalogRequest),
    UpdateError,
    CatalogResponse,
    Any
  ] =
    endpoint.patch
      .in("catalogs" / idPath)
      .in(authorizationHeader)
      .in(jsonBody[UpdateCatalogRequest].example(exampleUpdateRequest))
      .out(jsonBody[CatalogResponse].example(exampleCatalog))
      .errorOut(updateErrorOutput)
      .summary("Update a catalog entry")
      .description(
        "Full replace of the mutable fields: name/description/priceCents required, `sku` immutable, omitted optional fields are cleared (`longDescription`, `imageUrl`, `imageAlt`). `status` is the exception: omitted leaves it unchanged. Retire with `status: retired`, restore with `status: active`. Safe to repeat (only `updatedAt` advances). Body validated before lookup: 400, then 404. Needs the operator token; checked before anything else (401, then 400/404/409)."
      )
      .tag(tag)

  private val replaceCatalogEndpoint: PublicEndpoint[
    (CatalogId, Option[String], UpdateCatalogRequest),
    UpdateError,
    CatalogResponse,
    Any
  ] =
    endpoint.put
      .in("catalogs" / idPath)
      .in(authorizationHeader)
      .in(jsonBody[UpdateCatalogRequest].example(exampleUpdateRequest))
      .out(jsonBody[CatalogResponse].example(exampleCatalog))
      .errorOut(updateErrorOutput)
      .summary("Update a catalog entry (replace)")
      .description(
        "Same as PATCH. Needs the operator token; checked before anything else (401, then 400/404/409)."
      )
      .tag(tag)

  private val deleteCatalogEndpoint: PublicEndpoint[
    (CatalogId, Option[String]),
    DeleteError,
    Unit,
    Any
  ] =
    endpoint.delete
      .in("catalogs" / idPath)
      .in(authorizationHeader)
      .out(statusCode(StatusCode.NoContent))
      .errorOut(oneOf[DeleteError](unauthorizedVariant, notFoundVariant))
      .summary("Delete a catalog entry")
      .description(
        "Hard delete, for dev cleanup; operators retire instead (PATCH `status: retired`), so past orders keep resolving the SKU. Repeating returns 404. Needs the operator token; checked before anything else (401, then 400/404/409)."
      )
      .tag(tag)

  /** GET /catalogs: bad pagination, an unknown `status` filter or an over-long
    * `q` (400).
    */
  private type ListError =
    InvalidPagination.type | InvalidStatusFilter.type | InvalidSearch.type

  // One 400 variant: tapir merges same-status variants in the docs, keeping
  // only the first description, so both causes share one.
  private val listErrorOutput: EndpointOutput[ListError] =
    oneOf[ListError](
      oneOfDefaultVariant(
        statusCode(StatusCode.BadRequest)
          .and(
            errorBody(
              "`limit` outside 1–100, `offset` < 0, `status` not active, retired or all, or `q` over 100 characters.",
              invalidPaginationBody
            )
          )
          .map[ListError](e =>
            if (e == invalidStatusFilterBody) InvalidStatusFilter
            else if (e == invalidSearchBody) InvalidSearch
            else InvalidPagination
          ) {
            case InvalidPagination   => invalidPaginationBody
            case InvalidStatusFilter => invalidStatusFilterBody
            case InvalidSearch       => invalidSearchBody
          }
      )
    )

  private val listCatalogsEndpoint: PublicEndpoint[
    (Option[Int], Option[Int], Option[String], Option[String]),
    ListError,
    (List[CatalogSummaryResponse], String),
    Any
  ] =
    endpoint.get
      .in("catalogs")
      .in(
        query[Option[Int]]("limit")
          .description("Maximum entries to return (1–100, default 20).")
          .example(Some(20))
      )
      .in(
        query[Option[Int]]("offset")
          .description("Entries to skip (default 0).")
          .example(Some(0))
      )
      .in(
        query[Option[String]]("status")
          .description("`active` (default), `retired` or `all`.")
          .example(Some(CatalogStatus.Active.wire))
      )
      .in(
        query[Option[String]]("q")
          .description(
            "Case-insensitive substring of `name` or `sku`; trimmed, blank = no search, at most 100 characters. Searches are not cached."
          )
          .example(Some("submariner"))
      )
      .out(jsonBody[List[CatalogSummaryResponse]].example(List(exampleSummary)))
      .out(
        header[String]("X-Total-Count")
          .description(
            "Total entries matching `status` and `q`, independent of limit/offset."
          )
          .example("42")
      )
      .errorOut(listErrorOutput)
      .summary("List catalog entries")
      .description(
        "One page of card summaries (no `longDescription` — read `GET /catalogs/{id}`), newest first (ties by id); `X-Total-Count` is the true total. Filtered by `status` (default `active`, so retired products drop out of the storefront). Optional `q` searches name and SKU (admin search). Unsearched pages are cached per (status, limit, offset) with a 60s default TTL; every write invalidates all cached pages; falls back to Postgres if Redis fails. Bad limit/offset/status/q → 400."
      )
      .tag(tag)

  /** Bumps the list cache's generation after a successful write. A Redis
    * failure is logged and swallowed: the write already happened, and cached
    * pages still age out via their TTL.
    */
  private def invalidateList[F[_]: MonadThrow](
      cache: CatalogListCache[F],
      logger: StructuredLogger[F]
  ): F[Unit] =
    cache.invalidate.handleErrorWith(error =>
      logger.warn(Map("cache" -> "invalidate_error"), error)(
        "Catalog-list cache invalidation failed - write unaffected"
      )
    )

  /** Runs `write` only for a valid operator token; otherwise a WARN (never the
    * token) and 401.
    */
  private def guarded[F[_]: Monad, E >: OperatorUnauthorized.type, A](
      operatorAuth: OperatorAuth,
      authorization: Option[String],
      logger: StructuredLogger[F],
      context: Map[String, String]
  )(write: => F[Either[E, A]]): F[Either[E, A]] =
    operatorAuth.requireOperator(authorization) match {
      case Left(unauthorized) =>
        logger
          .warn(context)("Operator token rejected")
          .as(Left(unauthorized))
      case Right(_) => write
    }

  def serverEndpoint[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth
  ): ServerEndpoint[Any, F] =
    createCatalogEndpoint.serverLogic[F] { case (authorization, req) =>
      val context = Map("method" -> "POST", "path" -> "/catalogs")
      logger.info(context)("Received request") *>
        guarded[F, CreateError, CatalogResponse](
          operatorAuth,
          authorization,
          logger,
          context
        )(
          CatalogRules.newCatalog(
            req.name,
            req.description,
            req.priceCents,
            req.sku,
            req.longDescription,
            req.imageUrl,
            req.imageAlt
          ) match {
            case Left(invalid) =>
              logger
                .warn(Map("reason" -> invalid.reason))("Invalid catalog")
                .as(Left(invalid))
            case Right(valid) =>
              store
                .create(valid.details, valid.sku)
                .onError { case error =>
                  logger.error(Map.empty, error)(
                    "Persisting the catalog failed"
                  )
                }
                .flatMap {
                  case Left(duplicate) =>
                    logger
                      .warn(Map("sku" -> duplicate.sku))("SKU already exists")
                      .as(Left(duplicate))
                  case Right(entity) =>
                    invalidateList(cache, logger) *>
                      logger
                        .info(Map("catalog_id" -> CatalogId.render(entity.id)))(
                          "Request completed"
                        )
                        .as(Right(CatalogResponse(entity)))
                }
          }
        )
    }

  def getCatalogServerEndpoint[F[_]: Monad](
      store: CatalogStore[F],
      logger: StructuredLogger[F]
  ): ServerEndpoint[Any, F] =
    getCatalogEndpoint.serverLogic[F] { id =>
      val renderedId = CatalogId.render(id)
      for {
        _ <- logger.info(
          Map(
            "method" -> "GET",
            "path" -> s"/catalogs/$renderedId",
            "catalog_id" -> renderedId
          )
        )("Received request")
        result <- store.get(id).flatMap {
          case Some(entity) =>
            logger
              .info(Map("catalog_id" -> renderedId))("Request completed")
              .as(Right(CatalogResponse(entity)))
          case None =>
            logger
              .warn(Map("catalog_id" -> renderedId))("Catalog not found")
              .as(Left(CatalogNotFound))
        }
      } yield result
    }

  /** Shared handler for `PATCH` (partial update) and `PUT` (full replace) —
    * both call `CatalogStore.update` with the same required update body; only
    * the logged HTTP method differs.
    */
  private def updateLogic[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth,
      httpMethod: String
  )(
      id: CatalogId,
      authorization: Option[String],
      req: UpdateCatalogRequest
  ): F[Either[UpdateError, CatalogResponse]] = {
    val renderedId = CatalogId.render(id)
    val context = Map(
      "method" -> httpMethod,
      "path" -> s"/catalogs/$renderedId",
      "catalog_id" -> renderedId
    )
    for {
      _ <- logger.info(context)("Received request")
      result <- guarded[F, UpdateError, CatalogResponse](
        operatorAuth,
        authorization,
        logger,
        context
      )((for {
        details <- CatalogRules.details(
          req.name,
          req.description,
          req.priceCents,
          req.longDescription,
          req.imageUrl,
          req.imageAlt
        )
        status <- CatalogRules.status(req.status)
      } yield (details, status)) match {
        case Left(invalid) =>
          logger
            .warn(Map("catalog_id" -> renderedId, "reason" -> invalid.reason))(
              "Invalid catalog"
            )
            .as(Left(invalid))
        case Right((details, status)) =>
          store
            .update(id, details, status)
            .flatMap {
              case Some(entity) =>
                invalidateList(cache, logger) *>
                  logger
                    .info(Map("catalog_id" -> renderedId))("Request completed")
                    .as(Right(CatalogResponse(entity)))
              case None =>
                logger
                  .warn(Map("catalog_id" -> renderedId))("Catalog not found")
                  .as(Left(CatalogNotFound))
            }
      })
    } yield result
  }

  def updateCatalogServerEndpoint[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth
  ): ServerEndpoint[Any, F] =
    updateCatalogEndpoint.serverLogic[F] { case (id, authorization, req) =>
      updateLogic(store, logger, cache, operatorAuth, "PATCH")(
        id,
        authorization,
        req
      )
    }

  def replaceCatalogServerEndpoint[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth
  ): ServerEndpoint[Any, F] =
    replaceCatalogEndpoint.serverLogic[F] { case (id, authorization, req) =>
      updateLogic(store, logger, cache, operatorAuth, "PUT")(
        id,
        authorization,
        req
      )
    }

  def deleteCatalogServerEndpoint[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth
  ): ServerEndpoint[Any, F] =
    deleteCatalogEndpoint.serverLogic[F] { case (id, authorization) =>
      val renderedId = CatalogId.render(id)
      val context = Map(
        "method" -> "DELETE",
        "path" -> s"/catalogs/$renderedId",
        "catalog_id" -> renderedId
      )
      for {
        _ <- logger.info(context)("Received request")
        result <- guarded[F, DeleteError, Unit](
          operatorAuth,
          authorization,
          logger,
          context
        )(store.delete(id).flatMap {
          case true =>
            invalidateList(cache, logger) *>
              logger
                .info(Map("catalog_id" -> renderedId))("Request completed")
                .as(Right(()))
          case false =>
            logger
              .warn(Map("catalog_id" -> renderedId))("Catalog not found")
              .as(Left(CatalogNotFound))
        })
      } yield result
    }

  /** Cache-aside: a hit returns the cached page as-is; a miss queries
    * `CatalogStore.list` and caches the result under the generation the miss
    * reported (so a write racing the read can't leave a stale page behind). A
    * cache read error falls back to the store without caching, and a write
    * error is logged, so Redis being down never fails the request.
    */
  def listCatalogsServerEndpoint[F[_]: MonadThrow](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F]
  ): ServerEndpoint[Any, F] = {
    def pageContext(
        filter: CatalogStatusFilter,
        page: Page,
        cacheOutcome: String
    ): Map[String, String] =
      Map(
        "status" -> filter.wire,
        "limit" -> page.limit.toString,
        "offset" -> page.offset.toString,
        "cache" -> cacheOutcome
      )

    // Postgres is the source of truth; a failed cache write is logged, never
    // surfaced. `generation` is None after a cache read error: nothing to
    // file the page under, so it isn't cached.
    def fromStore(
        filter: CatalogStatusFilter,
        page: Page,
        generation: Option[Long]
    ): F[(List[CatalogSummaryResponse], String)] =
      for {
        (catalogs, total) <- store.list(
          filter,
          page.limit,
          page.offset
        )
        responses = catalogs.map(CatalogSummaryResponse(_))
        _ <- generation.traverse_(g =>
          cache
            .set(
              g,
              filter,
              page.limit,
              page.offset,
              responses,
              total
            )
            .handleErrorWith(error =>
              logger.warn(pageContext(filter, page, "write_error"), error)(
                "Catalog-list cache write failed - response unaffected"
              )
            )
        )
        _ <- logger.info(pageContext(filter, page, "miss"))(
          "Request completed"
        )
      } yield (responses, total.toString)

    def serve(
        filter: CatalogStatusFilter,
        page: Page
    ): F[(List[CatalogSummaryResponse], String)] =
      cache
        .get(filter, page.limit, page.offset)
        .attempt
        .flatMap {
          case Right(CachedPage.Hit(catalogs, total)) =>
            logger
              .info(pageContext(filter, page, "hit"))("Request completed")
              .as((catalogs, total.toString))
          case Right(CachedPage.Miss(generation)) =>
            fromStore(filter, page, Some(generation))
          case Left(error) =>
            logger.warn(pageContext(filter, page, "read_error"), error)(
              "Catalog-list cache read failed - falling back to Postgres"
            ) *> fromStore(filter, page, None)
        }

    // Admin searches (gluon ADM-18) go straight to Postgres: low traffic, and
    // caching them would put arbitrary text in Redis keys. The term itself is
    // never logged, only its length.
    def search(
        filter: CatalogStatusFilter,
        page: Page,
        term: CatalogSearch
    ): F[(List[CatalogSummaryResponse], String)] =
      for {
        (catalogs, total) <- store.list(
          filter,
          page.limit,
          page.offset,
          Some(term)
        )
        _ <- logger.info(
          pageContext(
            filter,
            page,
            "bypass"
          ) + ("q_length" -> term.term.length.toString)
        )("Request completed")
      } yield (catalogs.map(CatalogSummaryResponse(_)), total.toString)

    type Listed = (List[CatalogSummaryResponse], String)

    listCatalogsEndpoint.serverLogic[F] {
      case (limitParam, offsetParam, statusParam, qParam) =>
        val result: F[Either[ListError, Listed]] =
          (
            Page.from(limitParam, offsetParam),
            CatalogStatusFilter.from(statusParam),
            CatalogSearch.from(qParam)
          ) match {
            case (Left(invalid), _, _) =>
              logger
                .warn(
                  Map(
                    "limit" -> limitParam.fold("")(_.toString),
                    "offset" -> offsetParam.fold("")(_.toString)
                  )
                )("Invalid pagination parameters")
                .as(Left(invalid))
            case (_, Left(invalid), _) =>
              logger
                .warn(Map("status" -> statusParam.getOrElse("")))(
                  "Invalid status filter"
                )
                .as(Left(invalid))
            case (_, _, Left(invalid)) =>
              logger
                .warn(
                  Map("q_length" -> qParam.fold(0)(_.trim.length).toString)
                )(
                  "Invalid search"
                )
                .as(Left(invalid))
            case (Right(page), Right(filter), Right(None)) =>
              serve(filter, page).map(Right(_))
            case (Right(page), Right(filter), Right(Some(term))) =>
              search(filter, page, term).map(Right(_))
          }
        logger.info(Map("method" -> "GET", "path" -> "/catalogs"))(
          "Received request"
        ) *> result
    }
  }

  def routes[F[_]: Async](
      store: CatalogStore[F],
      logger: StructuredLogger[F],
      cache: CatalogListCache[F],
      operatorAuth: OperatorAuth
  ): HttpRoutes[F] =
    Http4sServerInterpreter[F]().toRoutes(
      List(
        serverEndpoint(store, logger, cache, operatorAuth),
        getCatalogServerEndpoint(store, logger),
        updateCatalogServerEndpoint(store, logger, cache, operatorAuth),
        replaceCatalogServerEndpoint(store, logger, cache, operatorAuth),
        deleteCatalogServerEndpoint(store, logger, cache, operatorAuth),
        listCatalogsServerEndpoint(store, logger, cache)
      )
    )
}
