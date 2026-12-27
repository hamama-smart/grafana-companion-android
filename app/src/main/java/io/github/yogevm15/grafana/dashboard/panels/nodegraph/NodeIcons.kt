package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.automirrored.rounded.Help
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector

/** The picture for one of Grafana's icon names; null for those with nothing alike. */
internal fun nodeIcon(name: String): ImageVector? = ICONS[name.lowercase().removePrefix("gf-").removePrefix("fa fa-").removePrefix("fa-")]

private val ICONS: Map<String, ImageVector> by lazy(LazyThreadSafetyMode.PUBLICATION) {
    listOf(
        Icons.Rounded.Storage to "database database-alt hdd server server-alt server-network server-network-alt",
        Icons.Rounded.Cloud to "cloud cloud-computing cloud-provider",
        Icons.Rounded.CloudUpload to "cloud-upload upload",
        Icons.Rounded.CloudDownload to "cloud-download download-alt import",
        Icons.Rounded.Apps to "apps grid service gf-service panel-add",
        Icons.Rounded.ViewInAr to "cube box package docker container kubernetes",
        Icons.Rounded.Person to "user user-circle",
        Icons.Rounded.Group to "users-alt users user-arrows team",
        Icons.Rounded.Public to "globe world",
        Icons.Rounded.Language to "web browser window",
        Icons.Rounded.Laptop to "laptop desktop monitor desktop-alt",
        Icons.Rounded.Smartphone to "mobile-android mobile phone",
        Icons.Rounded.Bolt to "bolt bolt-alt function lambda",
        Icons.Rounded.Mail to "envelope email envelope-alt message at",
        Icons.Rounded.Forum to "comment-alt comment-alt-message comment-alt-share comments-alt slack",
        Icons.Rounded.Lock to "lock key-skeleton-alt",
        Icons.Rounded.LockOpen to "unlock",
        Icons.Rounded.Shield to "shield shield-exclamation",
        Icons.Rounded.Layers to "layer-group layers-alt stack",
        Icons.Rounded.Settings to "cog gear settings",
        Icons.Rounded.Build to "wrench process adjust-circle",
        Icons.Rounded.Link to "link",
        Icons.Rounded.AccountTree to "sitemap network code-branch gf-traces traces",
        Icons.AutoMirrored.Rounded.CallSplit to "gf-interpolation-split fork channel-split",
        Icons.Rounded.Folder to "folder folder-open folder-plus",
        Icons.AutoMirrored.Rounded.Article to "file-alt docs document-info logs gf-logs file-blank list-ul",
        Icons.Rounded.Schedule to "clock-nine clock history calendar-alt",
        Icons.Rounded.BarChart to "graph-bar chart gf-bar-alignment-before",
        Icons.Rounded.Timeline to "chart-line gf-graph graph",
        Icons.Rounded.TableChart to "table",
        Icons.Rounded.Notifications to "bell",
        Icons.Rounded.Search to "search",
        Icons.Rounded.Home to "home home-alt estate",
        Icons.Rounded.Business to "building office",
        Icons.Rounded.Favorite to "heart",
        Icons.Rounded.Star to "star favorite",
        Icons.Rounded.BugReport to "bug",
        Icons.Rounded.LocalFireDepartment to "fire",
        Icons.Rounded.Warning to "exclamation-triangle warning",
        Icons.Rounded.Error to "exclamation-circle",
        Icons.Rounded.CheckCircle to "check check-circle check-square",
        Icons.Rounded.Cancel to "times times-circle",
        Icons.Rounded.Info to "info-circle info",
        Icons.AutoMirrored.Rounded.Help to "question-circle question",
        Icons.Rounded.Code to "brackets-curly code java-script",
        Icons.Rounded.Rocket to "rocket",
        Icons.Rounded.Power to "plug power",
        Icons.Rounded.Memory to "memory processor microchip cpu",
        Icons.Rounded.Router to "router wifi signal",
        Icons.Rounded.CreditCard to "credit-card dollar-alt",
        Icons.Rounded.ShoppingCart to "shopping-cart cart",
        Icons.Rounded.LocalShipping to "truck",
        Icons.Rounded.Label to "tag-alt tag",
        Icons.Rounded.Sync to "sync exchange-alt repeat",
        Icons.Rounded.SmartToy to "robot ai ai-sparkle",
        Icons.Rounded.Image to "gf-show-context camera image",
        Icons.Rounded.PlayArrow to "play play-circle",
        Icons.Rounded.Pause to "pause",
        Icons.Rounded.Hub to "channel-add kafka queue gf-prometheus",
    ).flatMap { (icon, names) -> names.split(' ').map { it.removePrefix("gf-") to icon } }.toMap()
}
