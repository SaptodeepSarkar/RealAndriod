The on boarding process will have 3 phases, all three serves a crucial role in the process of telling the user what is happening and what the app will do.

# Phase 1
Here tell the user about the features of the app like XR and that they can pin there app and use it like they are in a VR headset, but there reality will still exist.

**Prototype:** [`onboarding-phase-1.html`](onboarding-phase-1.html) (responsive, standalone).
### Screen Design
- Bottom part of the screen is black.
- The text is at the bottom.
- Down the text is a next button.
- In the upper half screen use the back camera and show the output.
- Overlay a transparent video that shows windows popping, app opening.
	- The upper should look like that the video is floating in there camera view.
	- Blend the bottom and upper part with Gaussian blur. 
- Components See [[Websites that have best UI]] 

## Phase 2 
This phase will show the user the hand tracking features. the layout will be same as Phase one.

### Screen Design
- Show a stick and dot overlay over the hand of the user and if no hands detected then ask the user to place there hand.

# Phase 3
This is the permission phase stage the camera permission will be asked at the moment of app launch and user cant proceed without that. All the permission required will be listed here and the user will be asked and navigated to the setting, No dead ends. Without any permission not being check the user cant proceed. 