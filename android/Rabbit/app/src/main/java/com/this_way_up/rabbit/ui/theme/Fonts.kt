package com.this_way_up.rabbit.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.this_way_up.rabbit.R

/** Zain (Google Fonts, SIL Open Font License), bundled in res/font. Weights checked against each file. */
val Zain: FontFamily = FontFamily(
    Font(R.font.zain_extralight, FontWeight.ExtraLight),
    Font(R.font.zain_light, FontWeight.Light),
    Font(R.font.zain_lightitalic, FontWeight.Light, FontStyle.Italic),
    Font(R.font.zain_regular, FontWeight.Normal),
    Font(R.font.zain_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.zain_bold, FontWeight.Bold),
    Font(R.font.zain_extrabold, FontWeight.ExtraBold),
    Font(R.font.zain_black, FontWeight.Black),
)
