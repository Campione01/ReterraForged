package com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;

public interface EnhancedBeardifierData {
	ObjectListIterator<EnhancedBeardifierRigid> moogs_structures_getEnhancedPieceIterator();
	ObjectListIterator<EnhancedJigsawJunction> moogs_structures_getEnhancedJunctionIterator();
}
