package www.xdyl.hygge.com

import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * 四个内嵌页的轻量 View Holder（替代 ViewBinding 生成类）。
 * 通过 findViewById 从 include 的页面根 View 中取控件，字段名与原 binding 保持一致。
 */
object HomeHolders {

    class Home(root: View) {
        val tvTitleLine1: TextView = root.findViewById(R.id.tvTitleLine1)
        val tvTitleLine2: TextView = root.findViewById(R.id.tvTitleLine2)
        val btnSettings: ImageButton = root.findViewById(R.id.btnSettings)
        val progressBar: LinearProgressIndicator = root.findViewById(R.id.progressBar)
        val tvStatus: TextView = root.findViewById(R.id.tvStatus)
        val logScroll: android.widget.ScrollView = root.findViewById(R.id.logScroll)
        val tvLog: TextView = root.findViewById(R.id.tvLog)
        val cardQuote: LinearLayout = root.findViewById(R.id.cardQuote)
        val tvQuoteTitle: TextView = root.findViewById(R.id.tvQuoteTitle)
        val tvQuoteChinese: TextView = root.findViewById(R.id.tvQuoteChinese)
        val tvQuoteEnglish: TextView = root.findViewById(R.id.tvQuoteEnglish)
        val tvQuoteAuthor: TextView = root.findViewById(R.id.tvQuoteAuthor)
        val tvQuoteAuthorEn: TextView = root.findViewById(R.id.tvQuoteAuthorEn)
    }

    class Community(root: View) {
        val btnBack: ImageButton = root.findViewById(R.id.btnBack)
        val tabAnnounce: TextView = root.findViewById(R.id.tabAnnounce)
        val tabForum: TextView = root.findViewById(R.id.tabForum)
        val tabRank: TextView = root.findViewById(R.id.tabRank)
        val tabPlaytime: TextView = root.findViewById(R.id.tabPlaytime)
        val chipTasks: TextView = root.findViewById(R.id.chipTasks)
        val chipPlayers: TextView = root.findViewById(R.id.chipPlayers)
        val chipMemorials: TextView = root.findViewById(R.id.chipMemorials)
        val chipMyItems: TextView = root.findViewById(R.id.chipMyItems)
        val chipPlaytime: TextView = root.findViewById(R.id.chipPlaytime)
        val chipMarket: TextView = root.findViewById(R.id.chipMarket)
        val chipPolls: TextView = root.findViewById(R.id.chipPolls)
        val chipSeasons: TextView = root.findViewById(R.id.chipSeasons)
        val chipSuggestions: TextView = root.findViewById(R.id.chipSuggestions)
        val chipPvp: TextView = root.findViewById(R.id.chipPvp)
        val chipBindings: TextView = root.findViewById(R.id.chipBindings)
        val chipAfdian: TextView = root.findViewById(R.id.chipAfdian)
        val chipYsm: TextView = root.findViewById(R.id.chipYsm)
        val chipChat: TextView = root.findViewById(R.id.chipChat)
        val chipEmojis: TextView = root.findViewById(R.id.chipEmojis)
        val chipCharacter: TextView = root.findViewById(R.id.chipCharacter)
        val fabNewPost: com.google.android.material.floatingactionbutton.FloatingActionButton = root.findViewById(R.id.fabNewPost)
        val featureScroll: android.view.View = root.findViewById(R.id.featureScroll)
        val featureContainer: android.widget.LinearLayout = root.findViewById(R.id.featureContainer)
        val communityProgress: LinearProgressIndicator = root.findViewById(R.id.communityProgress)
        val communityEmpty: TextView = root.findViewById(R.id.communityEmpty)
        val communityRecycler: RecyclerView = root.findViewById(R.id.communityRecycler)
    }

    class Shop(root: View) {
        val tvRedeemRate: TextView = root.findViewById(R.id.tvRedeemRate)
        val shopProgress: LinearProgressIndicator = root.findViewById(R.id.shopProgress)
        val shopEmpty: TextView = root.findViewById(R.id.shopEmpty)
        val shopRecycler: RecyclerView = root.findViewById(R.id.shopRecycler)
    }

    class Profile(root: View) {
        val profileCard: android.view.View = root.findViewById(R.id.profileCard)
        val ivAvatar: ImageView = root.findViewById(R.id.ivAvatar)
        val tvNickname: TextView = root.findViewById(R.id.tvNickname)
        val tvBio: TextView = root.findViewById(R.id.tvBio)
        val btnLogin: MaterialButton = root.findViewById(R.id.btnLogin)
        val btnRefreshProfile: MaterialButton = root.findViewById(R.id.btnRefreshProfile)
        val btnNotifications: MaterialButton = root.findViewById(R.id.btnNotifications)
        val tvMyTitle: TextView = root.findViewById(R.id.tvMyTitle)
        val tvCoins: TextView = root.findViewById(R.id.tvCoins)
        val btnAccountSettings: MaterialButton = root.findViewById(R.id.btnAccountSettings)
        val btnOpenSettings: MaterialButton = root.findViewById(R.id.btnOpenSettings)
        val btnLogout: MaterialButton = root.findViewById(R.id.btnLogout)
        val tvProfileStatus: TextView = root.findViewById(R.id.tvProfileStatus)
    }
    class Audio(root: View) {
        val tvAudioTitle: TextView = root.findViewById(R.id.tvAudioTitle)
        val tvAudioState: TextView = root.findViewById(R.id.tvAudioState)
        val tvAudioTime: TextView = root.findViewById(R.id.tvAudioTime)
        val sbAudioProgress: android.widget.SeekBar = root.findViewById(R.id.sbAudioProgress)
        val btnPickAudio: MaterialButton = root.findViewById(R.id.btnPickAudio)
        val btnAudioPlay: MaterialButton = root.findViewById(R.id.btnAudioPlay)
        val btnAudioStop: MaterialButton = root.findViewById(R.id.btnAudioStop)
        val lyricView: www.xdyl.hygge.com.lrc.LrcView = root.findViewById(R.id.lyricView)
    }
}