package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import org.json.JSONArray
import org.json.JSONObject

// A profile and a trace for trying things out, as the web page makes them up for its TestData source.

/** A function on each line, below the one that called it, with the time it took itself, now and in another run. */
private const val PROFILE = """total 0 0
 net/http.(*conn).serve 12 14
  net/http.serverHandler.ServeHTTP 9 9
   github.com/acme/shop/api.(*Router).ServeHTTP 21 20
    github.com/acme/shop/api.(*Server).ListProducts 34 36
     github.com/acme/shop/store.(*Catalog).Find 58 61
      database/sql.(*DB).QueryContext 46 45
       database/sql.(*DB).conn 23 71
       github.com/lib/pq.(*conn).query 88 92
        syscall.Syscall 310 322
        runtime.mallocgc 42 40
      github.com/acme/shop/store.scanProduct 131 96
       database/sql.convertAssign 77 80
       strconv.ParseFloat 54 52
     encoding/json.Marshal 25 0
      encoding/json.(*encodeState).marshal 44 0
       encoding/json.structEncoder.encode 168 0
        encoding/json.stringEncoder 121 0
        strconv.AppendFloat 63 0
        runtime.growslice 57 0
     github.com/acme/shop/fastjson.Append 0 148
      strconv.AppendFloat 0 66
    github.com/acme/shop/api.(*Server).Checkout 41 47
     github.com/acme/shop/cart.(*Cart).Total 66 63
      github.com/acme/shop/cart.discount 92 210
       regexp.(*Regexp).MatchString 38 156
        regexp.(*machine).step 114 298
     github.com/acme/shop/payment.(*Client).Charge 27 25
      crypto/tls.(*Conn).Write 36 34
       crypto/aes.gcmAesEnc 142 139
      net/http.(*Client).Do 31 33
       net/http.(*Transport).roundTrip 45 41
        syscall.Syscall 97 99
    github.com/acme/shop/api.(*Server).Search 18 17
     github.com/blevesearch/bleve.(*Index).Search 75 74
      github.com/blevesearch/bleve/search.(*Collector).Collect 189 186
       sort.Slice 82 84
        runtime.memmove 29 28
      github.com/RoaringBitmap/roaring.(*Bitmap).And 98 101
  net/http.(*conn).readRequest 47 48
   bufio.(*Reader).ReadLine 39 37
    syscall.Syscall 74 76
 runtime.gcBgMarkWorker 16 11
  runtime.systemstack 8 7
   runtime.gcDrain 133 92
    runtime.scanobject 276 187
     runtime.greyobject 104 70
     runtime.findObject 61 44
    runtime.markroot 48 39
 runtime.mcall 11 10
  runtime.park_m 19 21
   runtime.schedule 43 40
    runtime.findRunnable 87 89
     runtime.netpoll 62 60
 github.com/acme/shop/metrics.(*Exporter).Run 14 15
  github.com/prometheus/client_golang/prometheus.(*Registry).Gather 53 51
   sort.Sort 26 27
  compress/gzip.(*Writer).Write 71 69
   compress/flate.(*compressor).deflate 95 97"""

internal fun madeUpProfile(refId: String, isDiff: Boolean): Frame {
    val lines = PROFILE.lines()
    val levels = lines.map { line -> line.indexOfFirst { it != ' ' } }
    val words = lines.map { it.trim().split(' ') }
    fun self(run: Int) = words.map { it[run].toDouble() * 10_000_000 }
    /** What a function took together with all it called. */
    fun total(self: List<Double>) = self.toDoubleArray().also { sums ->
        for (i in levels.indices.reversed()) {
            var parent = i - 1
            while (parent >= 0 && levels[parent] >= levels[i]) parent--
            if (parent >= 0) sums[parent] += sums[i]
        }
    }.asList()
    fun column(name: String, values: List<Double>, unit: String? = "ns") = Field(name, FieldType.NUMBER, values, config = FieldConfig(unit = unit))
    val fields = listOf(
        column("level", levels.map { it.toDouble() }, null), column("value", total(self(1))), Field("label", FieldType.STRING, words.map { it[0] }),
        column("self", self(1)),
    )
    val other = if (isDiff) listOf(column("valueRight", total(self(2))), column("selfRight", self(2))) else emptyList()
    return Frame("response", refId, fields + other, FrameMeta(preferredVisualization = "flamegraph"))
}

private val SERVICES = listOf(
    "frontend" to listOf("GET /checkout", "render page"), "cart" to listOf("Cart/Get", "Cart/Total"), "payment" to listOf("Payment/Charge", "sign request"),
    "stock" to listOf("Stock/Reserve", "SELECT items"), "mail" to listOf("send receipt", "queue"),
)

/** The same shape every time: each span calls up to three others, one after the other. */
internal fun madeUpTrace(refId: String, count: Int, now: Long): Frame {
    class Made(val number: Int, val parent: Int?, val from: Double, val length: Double)
    val spans = ArrayList<Made>()
    spans += Made(0, null, 0.0, 480.0)
    var next = 0
    while (spans.size < count.coerceIn(1, 10_000)) {
        val parent = spans[next++]
        for (child in 0 until 3) {
            if (spans.size >= count) break
            spans += Made(spans.size, parent.number, parent.from + parent.length * (0.04 + child * 0.31), parent.length * (0.18 + (spans.size * 7 % 11) * 0.01))
        }
    }
    fun id(number: Int) = "5b8efff798%06x".format(number)
    fun tags(vararg tags: Pair<String, Any>) = JSONArray(tags.map { (key, value) -> JSONObject().put("key", key).put("value", value) })
    return traceFrame(spans, refId) { span ->
        val (service, operations) = SERVICES[span.number * 5 % 7 % SERVICES.size]
        val start = now - 30 * 60_000 + span.from
        val failed = span.number % 13 == 7
        val event = JSONObject().put("timestamp", start + span.length / 2)
            .put("fields", if (failed) tags("event" to "exception", "message" to "connection refused") else tags("event" to "retry", "attempt" to 2))
        listOf(
            "5b8efff798038103d269b633813fc60c", id(span.number), span.parent?.let(::id), operations[span.number % 2], service,
            tags("host.name" to "$service-1", "service.version" to "1.4.${span.number % 3}"), start, span.length,
            if (failed || span.number % 4 == 1) JSONArray().put(event) else JSONArray(), JSONArray(),
            if (failed) tags("http.status_code" to 500, "error" to true) else tags("http.status_code" to 200, "thread" to span.number % 8),
            if (span.number % 17 == 3) JSONArray().put("The clock of this host may be wrong") else null,
        )
    }
}
