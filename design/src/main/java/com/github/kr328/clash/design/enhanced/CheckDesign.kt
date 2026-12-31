package com.github.kr328.clash.design.enhanced

import android.content.Context
import com.github.kr328.clash.design.Design
import com.github.kr328.clash.design.databinding.EnhancedCheckBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root

class CheckDesign(context: Context) : Design<Unit>(context) {
    val binding = EnhancedCheckBinding.inflate(context.layoutInflater, context.root, false)
        .also { it.surface = surface }
    override val root get() = binding.root
}
