function showPopup(popupId) {
    var hp = document.getElementById(popupId || "claimHoverPopup");
    hp.style.display = "block";
}

function hidePopup() {
    document.querySelectorAll(".claim-popup").forEach(function (hp) {
        hp.style.display = "none";
    });
}

function display(error) {
    var reasonText = document.getElementById("errordesc");
    claimBuildAction.getReason(error, function(content) {
        reasonText.textContent = content.responseObject();
    });
}

Behaviour.specify("A#claim", "AbstractClaimBuildAction_claim", 0, function (element) {
    element.addEventListener("click", (event) => {
        event.preventDefault();
        showPopup();
    });
});

Behaviour.specify("A#reassign", "AbstractClaimBuildAction_reassign", 0, function (element) {
    element.addEventListener("click", (event) => {
        event.preventDefault();
        showPopup();
    });
});

Behaviour.specify("A#editReason", "AbstractClaimBuildAction_editReason", 0, function (element) {
    element.addEventListener("click", (event) => {
        event.preventDefault();
        showPopup("claimReasonPopup");
    });
});

Behaviour.specify(".claim-hide-popup", "AbstractClaimBuildAction_hide-popup", 0, function (element) {
    element.addEventListener("click", (event) => {
        hidePopup();
    });
});

Behaviour.specify(".claim-bfa-display-error", "AbstractClaimBuildAction_display-bfa-error", 0, function (element) {
    element.addEventListener("change", (event) => {
        display(event.target.value);
    });
});
