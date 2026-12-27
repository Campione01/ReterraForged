package com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;

public interface EnhancedBeardifierData {
	ObjectListIterator<EnhancedBeardifierRigid> yungsapi_getEnhancedPieceIterator();
	ObjectListIterator<EnhancedJigsawJunction> yungsapi_getEnhancedJunctionIterator();
}
